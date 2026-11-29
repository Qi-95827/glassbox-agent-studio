package dev.workbench.framework.outbound;

import dev.workbench.framework.i18n.LocalizedMessages;
import dev.workbench.framework.tool.PrivateToolSpec;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * L2 受控 HTTP 工具的请求装配与目标校验。
 *
 * <p>职责边界：
 *
 * <ul>
 *   <li>只按冻结配置拼装 URI：origin 不可变，路径模板逐段编码，查询参数名必须在白名单内；
 *   <li>在<b>剩余预算内</b>用有界解析池调用一次 {@link OutboundUrlGuard.HostResolver}，校验全部 A/AAAA
 *       地址并强制禁回环，产出不可变的 {@link ValidatedTarget}；
 *   <li>超时或队列已满立即失败；迟到的解析结果无法发送，因为它拿不到本次调用的通行凭证。
 * </ul>
 *
 * <p>已知边界：本类不做 IP 固定的最终核验，那是 {@link PinnedOutboundHttpClient} 的网络拦截器职责；
 * 也不解密任何凭据，凭据只在最后一步由发送方按需注入。
 */
@org.springframework.stereotype.Component
public final class ToolHttpRequestGuard {
  /** 解析工作池上限：有界队列 + 固定线程数，避免并发请求堆出无界任务。 */
  private static final int RESOLVER_THREADS = 2;

  private static final int RESOLVER_QUEUE = 16;

  private final OutboundUrlGuard.HostResolver resolver;
  private final ExecutorService resolverPool;

  /** 生产装配入口：真实 DNS 解析 + 有界守护线程池。 */
  @org.springframework.beans.factory.annotation.Autowired
  public ToolHttpRequestGuard() {
    this(InetAddress::getAllByName, defaultPool());
  }

  public ToolHttpRequestGuard(OutboundUrlGuard.HostResolver resolver) {
    this(resolver, defaultPool());
  }

  public ToolHttpRequestGuard(OutboundUrlGuard.HostResolver resolver, ExecutorService resolverPool) {
    this.resolver = resolver == null ? InetAddress::getAllByName : resolver;
    this.resolverPool = resolverPool == null ? defaultPool() : resolverPool;
  }

  private static ExecutorService defaultPool() {
    AtomicInteger index = new AtomicInteger();
    return new ThreadPoolExecutor(
        RESOLVER_THREADS,
        RESOLVER_THREADS,
        30,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(RESOLVER_QUEUE),
        runnable -> {
          Thread thread = new Thread(runnable, "tool-http-resolver-" + index.incrementAndGet());
          thread.setDaemon(true);
          return thread;
        },
        new ThreadPoolExecutor.AbortPolicy());
  }

  /** 固定重定向策略的失败原因；调用方据此映射为工具错误码，不重试。 */
  public static final class Rejected extends IllegalArgumentException {
    private final String code;

    Rejected(String code, String message) {
      super(message);
      this.code = code;
    }

    public String code() {
      return code;
    }
  }

  /**
   * 在截止时间前完成一次解析并产出固定目标。
   *
   * @param spec 冻结的私有工具声明
   * @param pathParams 路径模板参数（可空）
   * @param query 查询参数（只允许白名单键）
   * @param deadlineNanos 单调时钟截止时间，必须从 DNS 预校验之前开始计时
   */
  public ValidatedTarget validate(
      PrivateToolSpec spec,
      Map<String, String> pathParams,
      Map<String, String> query,
      long deadlineNanos) {
    if (spec == null || spec.http() == null)
      throw new Rejected("HTTP_NOT_CONFIGURED", "该工具不是受控 HTTP 工具。");
    URI uri = buildUri(spec.http(), pathParams, query);
    String host = uri.getHost();
    if (host == null || host.isBlank())
      throw new Rejected("HTTP_HOST_MISSING", "受控 HTTP 目标缺少主机名。");
    long remaining = deadlineNanos - System.nanoTime();
    if (remaining <= 0) throw new Rejected("HTTP_DEADLINE_EXCEEDED", "受控 HTTP 调用已超过总时限。");
    List<InetAddress> addresses = resolveOnce(host, remaining);
    checkAddresses(host, addresses);
    return new ValidatedTarget(uri, host, addresses);
  }

  /** 按冻结配置拼装 URI：路径逐段编码，查询键必须命中白名单。 */
  URI buildUri(
      PrivateToolSpec.Http config, Map<String, String> pathParams, Map<String, String> query) {
    String path = config.pathTemplate();
    Map<String, String> params = pathParams == null ? Map.of() : pathParams;
    for (Map.Entry<String, String> entry : params.entrySet()) {
      String placeholder = "{" + entry.getKey() + "}";
      if (!path.contains(placeholder)) continue;
      path = path.replace(placeholder, encodePathSegment(entry.getValue()));
    }
    if (path.contains("{") || path.contains("}"))
      throw new Rejected("HTTP_PATH_PARAM_MISSING", "路径模板仍有未填充的参数。");
    Map<String, String> sortedQuery = new LinkedHashMap<>();
    if (query != null) {
      List<String> keys = new ArrayList<>(query.keySet());
      keys.sort(String::compareTo);
      for (String key : keys) {
        if (!config.allowedQueryKeys().contains(key))
          throw new Rejected("HTTP_QUERY_KEY_FORBIDDEN", "查询参数不在白名单内：" + key);
        String value = query.get(key);
        sortedQuery.put(key, value == null ? "" : value);
      }
    }
    // 手工拼装原始 URI：多参 URI 构造器会把已编码的 % 再编码一次，导致路径与查询串被双重转义。
    URI origin = URI.create(config.origin());
    StringBuilder raw = new StringBuilder(origin.getScheme()).append("://").append(origin.getHost());
    if (origin.getPort() > 0) raw.append(':').append(origin.getPort());
    if (!path.startsWith("/")) raw.append('/');
    raw.append(path);
    if (!sortedQuery.isEmpty()) {
      raw.append('?');
      boolean first = true;
      for (Map.Entry<String, String> entry : sortedQuery.entrySet()) {
        if (!first) raw.append('&');
        first = false;
        raw.append(encodeQueryComponent(entry.getKey()))
            .append('=')
            .append(encodeQueryComponent(entry.getValue()));
      }
    }
    try {
      return URI.create(raw.toString());
    } catch (IllegalArgumentException e) {
      throw new Rejected("HTTP_URI_INVALID", "受控 HTTP 请求地址无法规范化。");
    }
  }

  /** 单次解析：Future 只提交一次，超时即取消；迟到的结果不会再进入任何调用。 */
  private List<InetAddress> resolveOnce(String host, long remainingNanos) {
    Future<InetAddress[]> future;
    try {
      future = resolverPool.submit(() -> resolver.resolve(host));
    } catch (java.util.concurrent.RejectedExecutionException e) {
      throw new Rejected("HTTP_RESOLVER_BUSY", "出站解析队列已满，本次调用未发送。");
    }
    try {
      InetAddress[] resolved = future.get(remainingNanos, TimeUnit.NANOSECONDS);
      if (resolved == null || resolved.length == 0)
        throw new Rejected("HTTP_UNRESOLVED", "目标主机没有解析出任何地址。");
      return List.of(resolved);
    } catch (TimeoutException e) {
      future.cancel(true);
      throw new Rejected("HTTP_RESOLVER_TIMEOUT", "目标主机解析超出总时限，本次调用未发送。");
    } catch (ExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof UnknownHostException)
        throw new Rejected("HTTP_UNRESOLVED", "目标主机无法解析。");
      throw new Rejected("HTTP_UNRESOLVED", "目标主机解析失败，本次调用未发送。");
    } catch (InterruptedException e) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      throw new Rejected("HTTP_INTERRUPTED", "出站解析被中断，本次调用未发送。");
    }
  }

  /** 强制禁回环：L2 HTTP 工具永不允许访问本机与内网地址，也不存在放行开关。 */
  private static void checkAddresses(String host, List<InetAddress> addresses) {
    for (InetAddress address : addresses) {
      if (address == null) throw new Rejected("HTTP_UNRESOLVED", "目标主机解析结果包含空地址。");
      if (OutboundUrlGuard.isLoopback(address))
        throw new Rejected("HTTP_LOOPBACK_FORBIDDEN", "受控 HTTP 工具禁止访问回环地址：" + host);
      if (OutboundUrlGuard.isBlocked(address))
        throw new Rejected("HTTP_PRIVATE_FORBIDDEN", "受控 HTTP 工具禁止访问内网或保留地址：" + host);
    }
  }

  private static String encodePathSegment(String value) {
    if (value == null) throw new Rejected("HTTP_PATH_PARAM_INVALID", "路径参数不能为空。");
    String encoded = java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
    // URLEncoder 按表单编码会把空格变成 +，路径段必须是 %20；斜杠与点点必须整体拒绝。
    encoded = encoded.replace("+", "%20");
    if (encoded.contains("/") || encoded.equals("..") || encoded.contains("%2F"))
      throw new Rejected("HTTP_PATH_PARAM_INVALID", "路径参数不得包含路径分隔符或上级目录。");
    return encoded;
  }

  private static String encodeQueryComponent(String value) {
    return java.net.URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
  }

  /** 供测试与诊断使用的稳定标签；不包含任何凭据。 */
  public static String label(URI uri) {
    return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "")
        + uri.getPath();
  }

  /** 请求方法语义：只有 GET 是只读，其余一律按写语义处理。 */
  public static boolean readOnly(String method) {
    return "GET".equalsIgnoreCase(method == null ? "" : method.strip());
  }

  /** 超时上限与默认值统一由框架常量约束，避免调用方各写一套。 */
  public static Duration timeout(PrivateToolSpec.Http config) {
    long millis =
        config == null
            ? PrivateToolSpec.MAX_TIMEOUT_MS
            : Math.min(config.timeoutMs(), PrivateToolSpec.MAX_TIMEOUT_MS);
    return Duration.ofMillis(Math.max(1, millis));
  }

  static String localized(String key, String fallback) {
    String message = LocalizedMessages.get(key);
    return message == null || message.isBlank() ? fallback : message;
  }

  /** 关闭解析池；仅测试与优雅停机使用。 */
  public void close() {
    resolverPool.shutdownNow();
  }

  String poolName() {
    return resolverPool.getClass().getSimpleName().toLowerCase(Locale.ROOT);
  }
}
