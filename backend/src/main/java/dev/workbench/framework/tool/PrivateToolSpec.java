package dev.workbench.framework.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.domain.AgentRole;
import dev.workbench.domain.ToolKind;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 私有工具声明（private-tool-v2）的服务端解析结果。
 *
 * <p>解析在「保存 / 发布 / 预览 / 装配」四处共用同一份代码：扩展名归一、L2 HTTP 配置冻结、 规范摘要计算与角色裁定都只在这里定义一次，避免预览与执行期各算一套。
 *
 * <p>已知边界：provider 摘要只覆盖声明字段，不覆盖凭据密文；凭据可用性由运行时按
 * {@code (tool_id, secret_version)} 单独校验。
 */
public record PrivateToolSpec(
    String toolId,
    String name,
    String description,
    String executorKind,
    String specProtocol,
    String riskLevel,
    List<String> fileExtensions,
    Http http,
    String configJson,
    Integer secretVersion,
    String specSha256,
    int version,
    List<String> allowedPathPatterns) {

  public PrivateToolSpec {
    fileExtensions = fileExtensions == null ? List.of() : List.copyOf(fileExtensions);
    allowedPathPatterns =
        allowedPathPatterns == null ? List.of() : normalizePathPatterns(allowedPathPatterns);
  }

  /** 写入工具的相对路径 glob；空表示不额外收窄（历史工具保持原行为）。 */
  private static List<String> normalizePathPatterns(List<String> patterns) {
    var normalized = new java.util.ArrayList<String>();
    for (String pattern : patterns) {
      if (pattern == null || pattern.isBlank())
        throw new IllegalArgumentException("写入路径模式不能为空。");
      String value = pattern.strip().replace('\\', '/');
      if (value.startsWith("/")
          || value.contains("..")
          || !value.matches("[A-Za-z0-9._*?/\\[\\]{},-]{1,128}"))
        throw new IllegalArgumentException("写入路径模式必须是工作区相对路径 glob：" + pattern);
      if (!normalized.contains(value)) normalized.add(value);
    }
    return List.copyOf(normalized);
  }

  /** 兼容只声明规范字段的构造：版本未知记为 0。 */
  public PrivateToolSpec(
      String toolId,
      String name,
      String description,
      String executorKind,
      String specProtocol,
      String riskLevel,
      List<String> fileExtensions,
      Http http,
      String configJson,
      Integer secretVersion,
      String specSha256) {
    this(
        toolId,
        name,
        description,
        executorKind,
        specProtocol,
        riskLevel,
        fileExtensions,
        http,
        configJson,
        secretVersion,
        specSha256,
        0,
        List.of());
  }

  public static final String PROTOCOL_V1 = "private-tool-v1";
  public static final String PROTOCOL_V2 = "private-tool-v2";
  public static final Set<String> EXECUTORS = Set.of("READ", "SEARCH", "WRITE", "HTTP");
  public static final long MAX_TIMEOUT_MS = 30_000L;
  public static final long MAX_RESPONSE_BYTES = 256L * 1024L;
  public static final long MAX_REQUEST_BYTES = 256L * 1024L;
  private static final Set<String> METHODS = Set.of("GET", "POST", "PUT");

  /** L2 HTTP 的冻结配置；非 HTTP 工具为 {@code null}。 */
  public record Http(
      String origin,
      String method,
      String pathTemplate,
      List<String> allowedQueryKeys,
      List<String> allowedPathPatterns,
      long maxBytes,
      long timeoutMs,
      long maxResponseBytes) {
    public Http {
      allowedQueryKeys = allowedQueryKeys == null ? List.of() : List.copyOf(allowedQueryKeys);
      allowedPathPatterns =
          allowedPathPatterns == null ? List.of() : List.copyOf(allowedPathPatterns);
    }

    public boolean readOnly() {
      return "GET".equals(method);
    }

    public ToolEffect effect() {
      return readOnly() ? ToolEffect.READ_ONLY : ToolEffect.WRITE;
    }
  }

  /** 从数据库行字段解析并计算规范摘要；任何非法配置都在此处被拒绝。 */
  public static PrivateToolSpec parse(
      ObjectMapper json,
      String toolId,
      String name,
      String description,
      String executorKind,
      String specProtocol,
      String riskLevel,
      String fileExtensionsJson,
      String configJson,
      Integer secretVersion) {
    String executor = normalizeExecutor(executorKind);
    List<String> extensions = readExtensions(json, fileExtensionsJson);
    Http http = "HTTP".equals(executor) ? parseHttp(json, configJson) : null;
    if (http != null && secretVersion != null && !http.origin().startsWith("https://"))
      throw new IllegalArgumentException("携密 HTTP 工具必须使用 https 目标，明文 http 一律拒绝。");
    List<String> patterns =
        "WRITE".equals(executor) ? readPathPatterns(json, configJson) : List.of();
    String normalizedConfig =
        http != null
            ? writeHttp(json, http)
            : "WRITE".equals(executor) && !patterns.isEmpty()
                ? writePathPatterns(json, patterns)
                : null;
    String protocol =
        specProtocol == null || specProtocol.isBlank() ? PROTOCOL_V1 : specProtocol.strip();
    String declaredRisk = normalizeRisk(riskLevel);
    String effectiveRisk = effectiveRisk(executor, http, declaredRisk);
    String digest =
        digest(
            json,
            protocol,
            toolId,
            name,
            description,
            executor,
            effectiveRisk,
            extensions,
            http,
            secretVersion,
            patterns);
    return new PrivateToolSpec(
        toolId,
        name,
        description,
        executor,
        protocol,
        effectiveRisk,
        extensions,
        http,
        normalizedConfig,
        secretVersion,
        digest,
        0,
        patterns);
  }

  /**
   * 历史 v1 只读快照的兼容构造：只声明执行器、扩展名与既有摘要，不重新计算规范摘要。
   *
   * <p>旧运行的装配快照里保存的是 v1 摘要，重新计算会让「同一版本的授予摘要」在升级后漂移。
   */
  public static PrivateToolSpec legacy(
      String toolId,
      String name,
      String executorKind,
      List<String> fileExtensions,
      String specSha256) {
    String executor = normalizeExecutor(executorKind);
    List<String> extensions =
        fileExtensions == null
            ? List.of()
            : fileExtensions.stream()
                .filter(item -> item != null && !item.isBlank())
                .map(item -> item.strip().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
    String risk =
        "WRITE".equals(executor) ? ToolRiskLevel.HIGH.name() : ToolRiskLevel.LOW.name();
    return new PrivateToolSpec(
        toolId,
        name,
        name,
        executor,
        PROTOCOL_V1,
        risk,
        extensions,
        null,
        null,
        null,
        specSha256 == null ? "" : specSha256,
        0,
        List.of());
  }

  /** 记录固定版本号；装配契约需要把「来源版本」透出给审批与玻璃盒。 */
  public PrivateToolSpec withVersion(int version) {
    return new PrivateToolSpec(
        toolId,
        name,
        description,
        executorKind,
        specProtocol,
        riskLevel,
        fileExtensions,
        http,
        configJson,
        secretVersion,
        specSha256,
        version,
        allowedPathPatterns);
  }

  /** L2 HTTP 工具必须引用一个已存在的凭据版本；其余执行器不得携带凭据。 */  public boolean secretBound() {
    return "HTTP".equals(executorKind) && secretVersion != null;
  }

  public ToolKind kind() {
    return switch (executorKind) {
      case "SEARCH" -> ToolKind.WORKSPACE_SEARCH;
      case "WRITE" -> ToolKind.WORKSPACE_WRITE;
      case "HTTP" -> ToolKind.PRIVATE_HTTP;
      default -> ToolKind.WORKSPACE_READ;
    };
  }

  public ToolEffect effect() {
    return switch (executorKind) {
      case "WRITE" -> ToolEffect.WRITE;
      case "HTTP" -> http == null ? ToolEffect.READ_ONLY : http.effect();
      default -> ToolEffect.READ_ONLY;
    };
  }

  public ToolRiskLevel minimumRiskLevel() {
    return ToolRiskLevel.valueOf(riskLevel);
  }

  /**
   * 模型看到的稳定工具名：沿用历史前缀（{@code search_private_}/{@code read_private_}）并扩展写入与 HTTP，
   * 保证既有演示模型与历史装配快照仍能按前缀识别私有工具。
   */
  public String exposedName() {
    String suffix = toolId == null ? "tool" : toolId.replace("-", "");
    if (suffix.length() > 8) suffix = suffix.substring(0, 8);
    String prefix =
        switch (executorKind) {
          case "SEARCH" -> "search_private_";
          case "WRITE" -> "write_private_";
          case "HTTP" -> "http_private_";
          default -> "read_private_";
        };
    return prefix + suffix;
  }

  /** 一次授予：路径与扩展名已按节点授权收窄，风险级别为服务端强制值。 */
  public EffectiveToolGrant grant(List<String> allowedPaths) {
    return new EffectiveToolGrant(
        exposedName(),
        kind(),
        EffectiveToolGrant.SOURCE_PRIVATE,
        toolId,
        0,
        specSha256,
        effect(),
        minimumRiskLevel(),
        allowedPaths,
        fileExtensions);
  }

  /** 角色裁定：发布、预览与装配共用同一条规则，返回拒绝原因而不是静默裁剪。 */
  public static Admission decide(AgentRole role, PrivateToolSpec spec) {
    if (role == null) return Admission.deny("ROLE_UNKNOWN", "缺少节点角色，不能授予私有工具。");
    if (role == AgentRole.REVIEWER)
      return Admission.deny("REVIEWER_FORBIDDEN", "审查节点不能装配任何私有工具。");
    if (role == AgentRole.ANALYST) {
      return switch (spec.executorKind) {
        case "READ", "SEARCH" -> Admission.allow();
        case "WRITE" -> Admission.deny("ANALYST_WRITE_FORBIDDEN", "分析节点不能声明写入工具。");
        default ->
            spec.http != null
                    && spec.http.readOnly()
                    && spec.minimumRiskLevel() == ToolRiskLevel.LOW
                ? Admission.allow()
                : Admission.deny(
                    "ANALYST_HTTP_FORBIDDEN", "分析节点只能装配低风险只读 GET 的受控 HTTP 工具。");
      };
    }
    // CODER 允许全部执行器；写语义由服务端强制提升为 HIGH，前端无法降级。
    return Admission.allow();
  }

  /** 角色裁定结果；拒绝时携带稳定原因码，供预览漏斗与装配事件共用。 */
  public record Admission(boolean allowed, String reasonCode, String reason) {
    static Admission allow() {
      return new Admission(true, "", "");
    }

    static Admission deny(String code, String reason) {
      return new Admission(false, code, reason);
    }
  }

  /** 规范化摘要：字段顺序固定，HTTP 配置按键排序，凭据只记版本号。 */
  private static String digest(
      ObjectMapper json,
      String protocol,
      String toolId,
      String name,
      String description,
      String executor,
      String riskLevel,
      List<String> extensions,
      Http http,
      Integer secretVersion,
      List<String> allowedPathPatterns) {
    Map<String, Object> root = new LinkedHashMap<>();
    root.put("specProtocol", protocol);
    root.put("toolId", toolId);
    root.put("name", name);
    // 描述不参与身份：Agent 组件快照只冻结名称/执行器/配置；若把描述算进摘要，
    // 运行期按快照重建的摘要会与发布时（带描述）不一致，导致受控工具无法装配。
    root.put("executorKind", executor);
    root.put("riskLevel", riskLevel);
    root.put("fileExtensions", extensions);
    root.put("configJson", http == null ? null : httpMap(http));
    root.put("secretVersion", secretVersion);
    // 只有真正声明了写入路径模式才进摘要：历史工具的 specSha256 逐字节保持不变。
    if (allowedPathPatterns != null && !allowedPathPatterns.isEmpty())
      root.put("allowedPathPatterns", allowedPathPatterns);
    JsonNode node = json.valueToTree(root);
    return CanonicalJson.sha256(CanonicalJson.canonical(json, node));
  }

  /** 写入工具的路径 glob；配置为空返回空列表，非数组/非字符串立即拒绝。 */
  private static List<String> readPathPatterns(ObjectMapper json, String configJson) {
    if (configJson == null || configJson.isBlank()) return List.of();
    JsonNode root;
    try {
      root = json.readTree(configJson);
    } catch (java.io.IOException broken) {
      throw new IllegalArgumentException("私有工具配置不是合法 JSON。", broken);
    }
    if (root == null || !root.isObject()) return List.of();
    JsonNode node = root.get("allowedPathPatterns");
    if (node == null || node.isNull()) return List.of();
    if (!node.isArray()) throw new IllegalArgumentException("allowedPathPatterns 必须是字符串数组。");
    var patterns = new java.util.ArrayList<String>();
    for (JsonNode item : node) {
      if (!item.isTextual()) throw new IllegalArgumentException("allowedPathPatterns 必须是字符串数组。");
      patterns.add(item.asText());
    }
    return patterns;
  }

  private static String writePathPatterns(ObjectMapper json, List<String> patterns) {
    Map<String, Object> config = new LinkedHashMap<>();
    config.put("allowedPathPatterns", patterns);
    try {
      return CanonicalJson.canonical(json, json.valueToTree(config));
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("写入路径模式无法规范化。", e);
    }
  }

  static Map<String, Object> httpMap(Http http) {
    Map<String, Object> config = new LinkedHashMap<>();
    config.put("origin", http.origin());
    config.put("method", http.method());
    config.put("pathTemplate", http.pathTemplate());
    config.put("allowedQueryKeys", http.allowedQueryKeys());
    config.put("allowedPathPatterns", http.allowedPathPatterns());
    config.put("maxBytes", http.maxBytes());
    config.put("timeoutMs", http.timeoutMs());
    config.put("maxResponseBytes", http.maxResponseBytes());
    return config;
  }

  private static String writeHttp(ObjectMapper json, Http http) {
    try {
      return CanonicalJson.canonical(json, json.valueToTree(httpMap(http)));
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("受控 HTTP 配置无法序列化。", e);
    }
  }

  private static String normalizeExecutor(String executorKind) {
    String value =
        executorKind == null ? "" : executorKind.strip().toUpperCase(Locale.ROOT);
    if (!EXECUTORS.contains(value))
      throw new IllegalArgumentException("私有工具执行器只允许 READ、SEARCH、WRITE 或 HTTP。");
    return value;
  }

  private static String normalizeRisk(String riskLevel) {
    String value =
        riskLevel == null || riskLevel.isBlank()
            ? "LOW"
            : riskLevel.strip().toUpperCase(Locale.ROOT);
    try {
      ToolRiskLevel.valueOf(value);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("私有工具风险级别无效：" + riskLevel);
    }
    return value;
  }

  /** 写语义永远 HIGH：声明为 LOW 也按 HIGH 执行，前端无法降级。 */
  private static String effectiveRisk(String executor, Http http, String declared) {
    boolean write = "WRITE".equals(executor) || (http != null && !http.readOnly());
    return write ? ToolRiskLevel.HIGH.name() : declared;
  }

  private static List<String> readExtensions(ObjectMapper json, String fileExtensionsJson) {
    if (fileExtensionsJson == null || fileExtensionsJson.isBlank()) return List.of();
    try {
      var node = json.readTree(fileExtensionsJson);
      if (!node.isArray()) throw new IllegalArgumentException("工具扩展名必须是 JSON 数组。");
      var result = new ArrayList<String>();
      for (JsonNode item : node) {
        String text = item.asText("").strip().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) continue;
        if (text.length() > 20) throw new IllegalArgumentException("文件扩展名过长：" + text);
        if (!result.contains(text)) result.add(text);
      }
      if (result.size() > 10) throw new IllegalArgumentException("文件扩展名最多 10 个。");
      return List.copyOf(result);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalArgumentException("工具扩展名不是有效 JSON。", e);
    }
  }

  /** L2 HTTP 配置校验：origin 冻结、方法白名单、上限收敛，其余字段一律拒绝。 */
  private static Http parseHttp(ObjectMapper json, String configJson) {
    if (configJson == null || configJson.isBlank())
      throw new IllegalArgumentException("受控 HTTP 工具必须提供冻结配置。");
    JsonNode config;
    try {
      config = CanonicalJson.parse(json, configJson);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("受控 HTTP 配置不是有效 JSON。", e);
    }
    if (!config.isObject()) throw new IllegalArgumentException("受控 HTTP 配置必须是 JSON 对象。");
    String origin = text(config, "origin");
    URI uri = origin(origin);
    String method = text(config, "method").toUpperCase(Locale.ROOT);
    if (!METHODS.contains(method))
      throw new IllegalArgumentException("受控 HTTP 方法只允许 GET、POST 或 PUT。");
    String pathTemplate = text(config, "pathTemplate");
    if (pathTemplate.isEmpty()) throw new IllegalArgumentException("受控 HTTP 工具必须声明路径模板。");
    if (!pathTemplate.startsWith("/"))
      throw new IllegalArgumentException("路径模板必须以 / 开头，且不得包含 origin。");
    if (pathTemplate.contains("://") || pathTemplate.contains("#"))
      throw new IllegalArgumentException("路径模板不得包含协议或片段。");
    List<String> queryKeys = strings(config, "allowedQueryKeys");
    for (String key : queryKeys)
      if (!key.matches("[A-Za-z0-9_.-]{1,64}"))
        throw new IllegalArgumentException("查询参数名只允许字母、数字、下划线、点与连字符：" + key);
    List<String> patterns = strings(config, "allowedPathPatterns");
    long maxBytes = number(config, "maxBytes", MAX_REQUEST_BYTES);
    long timeoutMs = number(config, "timeoutMs", MAX_TIMEOUT_MS);
    long maxResponseBytes = number(config, "maxResponseBytes", MAX_RESPONSE_BYTES);
    if (maxBytes < 1 || maxBytes > MAX_REQUEST_BYTES)
      throw new IllegalArgumentException("请求体上限必须在 1 字节到 256 KB 之间。");
    if (timeoutMs < 1 || timeoutMs > MAX_TIMEOUT_MS)
      throw new IllegalArgumentException("超时上限必须不超过 30 秒。");
    if (maxResponseBytes < 1 || maxResponseBytes > MAX_RESPONSE_BYTES)
      throw new IllegalArgumentException("响应上限必须不超过 256 KB。");
    return new Http(
        uri.toString(),
        method,
        pathTemplate,
        queryKeys,
        patterns,
        maxBytes,
        timeoutMs,
        maxResponseBytes);
  }

  /** origin 只保留协议、主机与端口；userinfo、查询串与片段一律拒绝。 */
  private static URI origin(String origin) {
    if (origin == null || origin.isBlank())
      throw new IllegalArgumentException("受控 HTTP 工具必须声明目标 origin。");
    URI uri;
    try {
      uri = new URI(origin.strip());
    } catch (URISyntaxException e) {
      throw new IllegalArgumentException("目标 origin 不是合法 URL。", e);
    }
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    if (!scheme.equals("http") && !scheme.equals("https"))
      throw new IllegalArgumentException("目标 origin 只允许 http 或 https。");
    if (uri.getRawUserInfo() != null)
      throw new IllegalArgumentException("目标 origin 不得包含账号或密码。");
    if (uri.getRawQuery() != null || uri.getRawFragment() != null)
      throw new IllegalArgumentException("目标 origin 不得包含查询串或片段。");
    if (uri.getHost() == null || uri.getHost().isBlank())
      throw new IllegalArgumentException("目标 origin 缺少主机名。");
    String path = uri.getRawPath();
    if (path != null && !path.isBlank() && !path.equals("/"))
      throw new IllegalArgumentException("目标 origin 不得包含路径前缀。");
    try {
      return new URI(
          scheme,
          null,
          uri.getHost(),
          uri.getPort(),
          null,
          null,
          null);
    } catch (URISyntaxException e) {
      throw new IllegalArgumentException("目标 origin 无法规范化。", e);
    }
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.get(field);
    return value == null || value.isNull() ? "" : value.asText("").strip();
  }

  private static List<String> strings(JsonNode node, String field) {
    JsonNode value = node.get(field);
    if (value == null || value.isNull()) return List.of();
    if (!value.isArray()) throw new IllegalArgumentException(field + " 必须是 JSON 数组。");
    var result = new ArrayList<String>();
    for (JsonNode item : value) {
      String text = item.asText("").strip();
      if (!text.isEmpty() && !result.contains(text)) result.add(text);
    }
    return List.copyOf(result);
  }

  private static long number(JsonNode node, String field, long ceiling) {
    JsonNode value = node.get(field);
    if (value == null || value.isNull()) return ceiling;
    if (!value.isNumber()) throw new IllegalArgumentException(field + " 必须是数字。");
    return value.asLong();
  }
}
