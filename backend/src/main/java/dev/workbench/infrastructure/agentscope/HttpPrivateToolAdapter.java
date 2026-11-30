package dev.workbench.infrastructure.agentscope;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.domain.ToolKind;
import dev.workbench.framework.outbound.PinnedOutboundHttpClient;
import dev.workbench.framework.outbound.ToolHttpRequestGuard;
import dev.workbench.framework.outbound.ValidatedTarget;
import dev.workbench.framework.tool.AgentToolContext;
import dev.workbench.framework.tool.CanonicalJson;
import dev.workbench.framework.tool.EffectiveToolGrant;
import dev.workbench.framework.tool.PrivateToolSpec;
import dev.workbench.framework.tool.ToolRiskLevel;
import dev.workbench.framework.tool.ToolSpecification;
import dev.workbench.privateagent.PrivateToolSecretService;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.springframework.stereotype.Component;

/**
 * L2 受控 HTTP 工具适配器。
 *
 * <p>模型只能提供已声明的 {@code pathParams}/{@code query}/{@code body} 三个字符串参数；目标 origin、
 * 方法、超时、响应上限与凭据全部来自冻结契约。
 *
 * <p>发送顺序与安全边界：
 *
 * <ol>
 *   <li>按单调时钟设定截止时间，在<b>解析之前</b>起算；
 *   <li>{@link ToolHttpRequestGuard} 在剩余预算内做一次 DNS 校验，产出固定地址；
 *   <li>持有该工具的<b>读锁</b>，校验凭据版本仍有效并解密；
 *   <li>{@link PinnedOutboundHttpClient} 的网络拦截器复核真实对端后才注入 Header 并发送；
 *   <li>期间不持有数据库事务；凭据明文不出现在返回值、异常、轨迹与审批材料中。
 * </ol>
 */
@Component
public class HttpPrivateToolAdapter {
  private final ToolHttpRequestGuard guard;
  private final PinnedOutboundHttpClient client;
  private final dev.workbench.framework.tool.PrivateToolCredentialPort secrets;
  private final dev.workbench.persistence.repository.PrivateToolVersionRepository toolVersions;
  private final ObjectMapper json;

  public HttpPrivateToolAdapter(
      ToolHttpRequestGuard guard,
      PinnedOutboundHttpClient client,
      dev.workbench.framework.tool.PrivateToolCredentialPort secrets,
      dev.workbench.persistence.repository.PrivateToolVersionRepository toolVersions,
      ObjectMapper json) {
    this.guard = guard;
    this.client = client;
    this.secrets = secrets;
    this.toolVersions = toolVersions;
    this.json = json;
  }

  /** 生成注册给模型的工具声明；名称与描述来自授予契约，模型看不到凭据。 */
  public ToolSpecification<?> specification(EffectiveToolGrant grant, AgentToolContext context) {
    var spec = requireSpec(grant);
    return new ToolSpecification<>(
        grant.exposedName(),
        description(grant, spec),
        List.of(
            new ToolSpecification.Parameter("pathParams", "路径参数 JSON 对象，键必须是路径模板中的占位符"),
            new ToolSpecification.Parameter("query", "查询参数 JSON 对象，键必须命中工具白名单"),
            new ToolSpecification.Parameter("body", "请求体文本；GET 请求忽略该参数")),
        List.of(grant.sourceId(), "v" + grant.sourceVersion(), grant.specSha256()),
        "调用受控 HTTP 工具：" + grant.exposedName(),
        arguments -> validateArguments(spec, arguments),
        (arguments, check) -> execute(grant, spec, arguments, check),
        (arguments, result) -> summarize(result),
        (arguments, result) -> null);
  }

  private String description(EffectiveToolGrant grant, PrivateToolSpec spec) {
    boolean english = dev.workbench.framework.prompt.PromptResourceLoader.isEnglish(null);
    String origin = spec.http() == null ? "" : spec.http().origin();
    return (english ? "Controlled HTTP call to " : "受控 HTTP 调用：")
        + origin
        + " "
        + (spec.http() == null ? "" : spec.http().method())
        + " "
        + (spec.http() == null ? "" : spec.http().pathTemplate())
        + (english
            ? "; origin, method, timeout and response limit are frozen by the tool version."
            : "；origin、方法、超时与响应上限由工具版本冻结。");
  }

  /** 参数校验：只允许三个声明键，值必须是 JSON 对象或纯文本，且不得包含任何请求头。 */
  private void validateArguments(PrivateToolSpec spec, Map<String, String> arguments) {
    if (arguments == null) throw new IllegalArgumentException("工具参数不能为空。");
    for (Map.Entry<String, String> entry : arguments.entrySet()) {
      String value = entry.getValue();
      if (value == null || value.isBlank()) continue;
      switch (entry.getKey()) {
        case "pathParams" -> parseObject(value, "路径参数");
        case "query" -> {
          JsonNode query = parseObject(value, "查询参数");
          var keys = query.fieldNames();
          while (keys.hasNext()) {
            String key = keys.next();
            if (!spec.http().allowedQueryKeys().contains(key))
              throw new IllegalArgumentException("查询参数不在白名单内：" + key);
          }
        }
        case "body" -> {
          if (value.length() > PrivateToolSpec.MAX_REQUEST_BYTES)
            throw new IllegalArgumentException("请求体超过 256 KB 上限。");
        }
        default -> throw new IllegalArgumentException("未声明的工具参数：" + entry.getKey());
      }
    }
  }

  private JsonNode parseObject(String value, String label) {
    try {
      JsonNode node = CanonicalJson.parse(json, value);
      if (!node.isObject()) throw new IllegalArgumentException(label + "必须是 JSON 对象。");
      return node;
    } catch (RuntimeException e) {
      if (e instanceof IllegalArgumentException) throw e;
      throw new IllegalArgumentException(label + "不是有效 JSON。", e);
    }
  }

  /** 执行：解析一次、拿读锁、解密、发送、限流读取，全程不持数据库事务。 */
  public String execute(
      EffectiveToolGrant grant,
      PrivateToolSpec spec,
      Map<String, String> arguments,
      Runnable check) {
    if (spec.http() == null) throw new IllegalStateException("该工具没有冻结的 HTTP 配置。");
    long timeoutMs = spec.http().timeoutMs();
    long deadline = System.nanoTime() + Duration.ofMillis(timeoutMs).toNanos();
    Map<String, String> pathParams = objectToMap(arguments.get("pathParams"));
    Map<String, String> query = objectToMap(arguments.get("query"));
    ValidatedTarget target = guard.validate(spec, pathParams, query, deadline);
    String body = "GET".equals(spec.http().method()) ? null : arguments.get("body");
    if (body != null && body.length() > spec.http().maxBytes())
      throw new IllegalArgumentException("请求体超过工具声明的上限。");
    check.run();
    java.util.concurrent.locks.ReadWriteLock lock = secrets.lockFor(grant.sourceId());
    var readLock = lock.readLock();
    // 读锁按单调总截止时间获取：等待轮换写锁的时间同样计入超时，不能无限阻塞。
    boolean locked = false;
    long waitNanos = Math.max(0L, deadline - System.nanoTime());
    try {
      try {
        locked = readLock.tryLock(waitNanos, java.util.concurrent.TimeUnit.NANOSECONDS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("受控 HTTP 调用在等待凭据锁时被中断，本次未发送。");
      }
      if (!locked) throw new IllegalStateException("受控 HTTP 调用在总时限内未取得凭据锁，本次未发送。");
      // 读锁从「校验凭据版本」一直持有到发送结束：轮换提交后的发送一定看到撤销。
      // 读锁从「校验凭据版本」一直持到发送结束：轮换提交后的发送一定看到撤销。
      secrets.requireLive(grant.sourceId(), spec.secretVersion());
      // 发送前只做「是否携密」的二次 HTTPS 校验，不解密；解密延后到客户端对端核验通过之后。
      requireHttpsForCredentials(spec, spec.secretVersion() != null);
      long remaining = deadline - System.nanoTime();
      if (remaining <= 0) throw new IllegalStateException("受控 HTTP 调用已超过总时限。");
      var lazyHeaders = new java.util.concurrent.atomic.AtomicReference<Map<String, String>>();
      var outcome =
          client.send(
              target,
              spec.http(),
              spec.http().method(),
              body,
              Duration.ofNanos(remaining),
              () -> {
                var cached = lazyHeaders.get();
                if (cached != null) return cached;
                var loaded = secrets.headers(grant.sourceId(), spec.secretVersion());
                lazyHeaders.compareAndSet(null, loaded);
                return lazyHeaders.get();
              });
      if (outcome.bodyOverLimit())
        throw new IllegalStateException("响应超过工具声明的上限，已中止并丢弃正文。");
      Map<String, String> credentialHeaders =
          lazyHeaders.get() == null ? Map.of() : lazyHeaders.get();
      return render(outcome.status(), redactCredentials(outcome.body(), credentialHeaders));
    } catch (PinnedOutboundHttpClient.SendFailure failure) {
      throw new IllegalStateException(message(failure.code()), failure);
    } catch (java.io.IOException failure) {
      throw new IllegalStateException("受控 HTTP 调用失败，未重试。", failure);
    } finally {
      if (locked) readLock.unlock();
    }
  }

  /**
   * 携密请求必须是 HTTPS：第二处强制（第一处在 {@code PrivateToolSpec.parse}）。
   *
   * <p>历史 v1 规格可能早于该校验落库；这里在发送前再次拦截，保证明文目标收到 0 个请求。
   */
  static void requireHttpsForCredentials(PrivateToolSpec spec, boolean secretConfigured) {
    if (!secretConfigured) return;
    String origin = spec.http() == null ? "" : spec.http().origin();
    if (!origin.startsWith("https://"))
      throw new IllegalStateException("携密 HTTP 调用必须使用 https 目标，本次未发送。");
  }

  /** 响应体在进入模型上下文/轨迹前擦除本次注入的凭据值及其 Base64、URL 编码变体。 */
  static String redactCredentials(String body, Map<String, String> credentialHeaders) {
    if (body == null || body.isEmpty() || credentialHeaders == null || credentialHeaders.isEmpty())
      return body;
    String redacted = body;
    java.util.Base64.Encoder base64 = java.util.Base64.getEncoder();
    for (String value : credentialHeaders.values()) {
      if (value == null || value.isBlank()) continue;
      // 同时覆盖完整头值（如 "Bearer sk-xxx"）与其中每个较长的秘密片段（如单独的 sk-xxx）。
      var candidates = new java.util.LinkedHashSet<String>();
      candidates.add(value);
      for (String part : value.split("\\s+"))
        if (part.length() >= 8) candidates.add(part);
      for (String candidate : candidates) {
        redacted = redacted.replace(candidate, "***");
        redacted =
            redacted.replace(
                base64.encodeToString(
                    candidate.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                "***");
        redacted =
            redacted.replace(
                java.net.URLEncoder.encode(candidate, java.nio.charset.StandardCharsets.UTF_8),
                "***");
      }
      int space = value.indexOf(' ');
      if (space > 0) redacted = redacted.replace(value.substring(space + 1), "***");
    }
    return redacted;
  }

  private static String message(String code) {
    return switch (code) {
      case "CREDENTIAL_VERSION_REVOKED" -> "凭据版本已撤销，本次调用未发送。";
      case "OUTBOUND_PEER_MISMATCH" -> "实际对端与冻结地址不一致，请求未发送。";
      case "OUTBOUND_ORIGIN_MISMATCH" -> "请求 origin 与冻结配置不一致，请求未发送。";
      case "OUTBOUND_TIMEOUT" -> "受控 HTTP 调用超出总时限，已终止。";
      case "OUTBOUND_CONNECTION_MISSING" -> "出站连接尚未建立，请求未发送。";
      default -> "受控 HTTP 调用失败，未重试。";
    };
  }

  private Map<String, String> objectToMap(String value) {
    if (value == null || value.isBlank()) return Map.of();
    JsonNode node = parseObject(value, "参数");
    var result = new LinkedHashMap<String, String>();
    var fields = node.fields();
    while (fields.hasNext()) {
      var entry = fields.next();
      if (!entry.getValue().isTextual() && !entry.getValue().isNumber())
        throw new IllegalArgumentException("参数值必须是字符串或数字：" + entry.getKey());
      result.put(entry.getKey(), entry.getValue().asText(""));
    }
    return Map.copyOf(result);
  }

  private String render(int status, String body) {
    String trimmed = body == null ? "" : body;
    if (trimmed.length() > 4000) trimmed = trimmed.substring(0, 4000) + "…";
    return "HTTP " + status + "\n" + trimmed;
  }

  private String summarize(Object result) {
    String text = String.valueOf(result);
    return text.length() <= 300 ? text : text.substring(0, 300) + "…";
  }

  /**
   * 重新解析授予对应的工具版本。
   *
   * <p>授予只携带摘要与版本号；真正的 HTTP 配置必须从当前数据库版本读回，避免调用方伪造配置。
   */
  private PrivateToolSpec requireSpec(EffectiveToolGrant grant) {
    var row =
        toolVersions
            .findByToolIdAndVersion(grant.sourceId(), grant.sourceVersion())
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "受控 HTTP 工具版本不存在：" + grant.sourceId() + " v" + grant.sourceVersion()));
    PrivateToolSpec spec =
        PrivateToolSpec.parse(
                json,
                row.getToolId(),
                row.getName(),
                row.getDescription(),
                row.getExecutorKind(),
                row.getSpecProtocol(),
                row.getRiskLevel(),
                row.getFileExtensionsJson(),
                row.getConfigJson(),
                row.getSecretVersion())
            .withVersion(row.getVersion());
    if (!spec.specSha256().equals(grant.specSha256()))
      throw new IllegalStateException("受控 HTTP 工具版本摘要与授予契约不一致，不能装配。");
    if (!"HTTP".equals(spec.executorKind()))
      throw new IllegalStateException("授予契约引用的不是受控 HTTP 工具。");
    return spec;
  }
}
