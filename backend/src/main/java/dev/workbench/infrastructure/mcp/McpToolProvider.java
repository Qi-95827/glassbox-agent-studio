package dev.workbench.infrastructure.mcp;

import dev.workbench.framework.agent.definition.PrivateAgentDefinitionSource;
import dev.workbench.persistence.entity.UserMcpServerEntity;
import dev.workbench.persistence.entity.UserMcpToolEntity;
import dev.workbench.persistence.repository.UserMcpServerRepository;
import dev.workbench.persistence.repository.UserMcpToolRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 已启用 MCP 工具的受控工具源。
 *
 * <p>工具名固定为 {@code mcp::<serverSlug>::<toolName>}；所有调用仍必须经过 ToolGateway 六道安检门
 * 与 Gate 5.5 高危审批，模型或 MCP Server 都不能绕过项目授权。
 *
 * <p>V7-1 起私有 Agent v2 可以固定一个 MCP 子集：{@code pinnedRefs} 为 {@code null} 时沿用「全部已启用」
 * 的历史行为（v1 兼容），为空列表时明确授予 0 项。
 */
@Component
public class McpToolProvider {
  private final UserMcpServerRepository servers;
  private final UserMcpToolRepository tools;
  private final dev.workbench.ownership.OwnershipService ownership;

  public McpToolProvider(
      UserMcpServerRepository servers,
      UserMcpToolRepository tools,
      dev.workbench.ownership.OwnershipService ownership) {
    this.servers = servers;
    this.tools = tools;
    this.ownership = ownership;
  }

  public List<Binding> bindingsForRun(String runId) {
    return bindingsForRun(runId, null);
  }

  /**
   * 按白名单精确筛选绑定。
   *
   * <p>漂移策略：工具被禁用/删除 → 直接不装配（运行期重置为不可用）；风险升级 → 保留绑定但由准入层拒绝；
   * schema 漂移 → 仍然装配，但 {@link Binding#schemaDrifted()} 为真，审批必须重新发起。
   */
  public List<Binding> bindingsForRun(
      String runId, List<PrivateAgentDefinitionSource.McpToolRefSpec> pinnedRefs) {
    if (runId == null || runId.isBlank()) return List.of();
    if (pinnedRefs != null && pinnedRefs.isEmpty()) return List.of();
    String taskId;
    try {
      taskId = ownership.taskIdOfRun(runId);
    } catch (RuntimeException e) {
      return List.of();
    }
    String owner =
        ownership
            .owner(dev.workbench.ownership.OwnershipService.TASK, taskId)
            .orElse("LOCAL");
    return bindingsForOwner(owner, pinnedRefs);
  }

  /**
   * 按执行归属解析实时绑定；预览与运行期共用同一解析，确保风险与漂移裁定一致。
   *
   * <p>{@code pinnedRefs} 为空表示「该归属下全部已启用工具」；非空时按 {@code serverId + toolName}
   * 精确绑定（slug 仅作兼容回退，改名后不会误命中）。
   */
  public List<Binding> bindingsForOwner(
      String owner, List<PrivateAgentDefinitionSource.McpToolRefSpec> pinnedRefs) {
    if (pinnedRefs != null && pinnedRefs.isEmpty()) return List.of();
    String ownerKey = owner == null || owner.isBlank() ? "LOCAL" : owner;
    var byName = new LinkedHashMap<String, PrivateAgentDefinitionSource.McpToolRefSpec>();
    var byId = new LinkedHashMap<String, PrivateAgentDefinitionSource.McpToolRefSpec>();
    if (pinnedRefs != null)
      for (var ref : pinnedRefs) {
        if (ref == null) continue;
        // 固定引用带不可变 serverId 时只进 byId：绝不允许同 slug 的替代服务器顶替。
        if (ref.serverId() != null && !ref.serverId().isBlank()) {
          byId.put(key(ref.serverId(), ref.toolName()), ref);
        } else {
          byName.put(key(ref.serverSlug(), ref.toolName()), ref);
        }
      }
    var result = new ArrayList<Binding>();
    for (var server : servers.findByOwnerScopeKeyAndEnabledTrueOrderByUpdatedAtDesc(ownerKey)) {
      for (var tool : tools.findByServerIdAndEnabledTrueOrderByNameAsc(server.getId())) {
        Binding binding = new Binding(server, tool, null);
        if (pinnedRefs == null) {
          result.add(binding);
          continue;
        }
        // 固定引用优先按不可变的服务器标识精确绑定；slug 只是可读名称，改名后不能用它继续命中。
        var pinned = byId.get(key(server.getId(), tool.getName()));
        if (pinned == null) pinned = byName.get(key(server.getSlug(), tool.getName()));
        if (pinned == null) continue;
        result.add(new Binding(server, tool, pinned));
      }
    }
    return result;
  }

  private static String key(String slug, String toolName) {
    return (slug == null ? "" : slug) + "::" + (toolName == null ? "" : toolName);
  }

  private static final com.fasterxml.jackson.databind.ObjectMapper SCHEMA_JSON =
      new com.fasterxml.jackson.databind.ObjectMapper()
          .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  /**
   * 严格解析 MCP 工具的 JSON Schema 对象：仅接受单个完整 JSON 对象，拒绝 {@code null}、数组、标量与尾随 token。
   *
   * <p>摘要计算（{@link Binding#schemaSha256()}）与运行期模型工具注册（{@code McpAgentTool}）共用同一解析入口，
   * 避免含尾随 JSON 的历史数据在两处产生口径分裂。
   */
  public static java.util.Optional<com.fasterxml.jackson.databind.node.ObjectNode>
      parseSchemaObject(String raw) {
    if (raw == null || raw.isBlank()) return java.util.Optional.empty();
    try {
      var node = SCHEMA_JSON.readTree(raw);
      if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode objectNode) {
        return java.util.Optional.of(objectNode);
      }
      return java.util.Optional.empty();
    } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
      return java.util.Optional.empty();
    }
  }

  /** 一条可装配的外部工具绑定；{@code pinned} 为空表示历史「全部启用」语义。 */
  public record Binding(
      UserMcpServerEntity server,
      UserMcpToolEntity tool,
      PrivateAgentDefinitionSource.McpToolRefSpec pinned) {
    /** 兼容既有测试与历史调用：按「全部启用」语义构造。 */
    public Binding(UserMcpServerEntity server, UserMcpToolEntity tool) {
      this(server, tool, null);
    }

    public String exposedName() {
      String slug = server.getSlug() == null ? "server" : server.getSlug();
      return "mcp::" + slug + "::" + tool.getName();
    }

    public String riskLevel() {
      if (schemaDrifted()) return "HIGH";
      String current = tool.getRiskLevel() == null ? "HIGH" : tool.getRiskLevel();
      // 风险只升不降：固定的历史风险快照也是下限，重探测降级不能把审批要求抹掉。
      if (pinned != null && pinned.riskLevel() != null) {
        boolean upgraded =
            rank(current) >= rank(pinned.riskLevel());
        return upgraded ? current : pinned.riskLevel();
      }
      return current;
    }

    /** schema 与固定摘要不一致时，审批必须重新发起。 */
    public boolean schemaDrifted() {
      if (pinned == null || pinned.schemaSha256() == null || pinned.schemaSha256().isBlank())
        return false;
      String current = schemaSha256();
      return current.isEmpty() || !current.equals(pinned.schemaSha256());
    }

    /**
     * 当前探测缓存的 schema 摘要；缺失、显式 JSON {@code null}、非对象、含尾随 token 或无法解析时均返回空串。
     *
     * <p>这样即使历史库中已存有 {@code "null"}、非对象或尾随垃圾内容，也会与模型工具注册共用同一严格解析器收口为空串。
     */
    public String schemaSha256() {
      String schema = tool.getInputSchemaJson();
      if (parseSchemaObject(schema).isEmpty()) return "";
      return dev.workbench.framework.tool.CanonicalJson.sha256(schema);
    }

    /**
     * 审批与装配共用同一份实时摘要：绑定真实 serverId + toolName + 当前 schema 摘要。
     *
     * <p>schema 缺失时没有可靠规格，必须返回空串交给审批层显式拒绝复用；不能把
     * {@code serverId|toolName|} 哈希成看似稳定的指纹。
     */
    public String specSha256() {
      String schema = schemaSha256();
      if (schema.isEmpty()) return "";
      String serverId = server.getId() == null ? "" : server.getId();
      String toolName = tool.getName() == null ? "" : tool.getName();
      return dev.workbench.framework.tool.CanonicalJson.sha256(
          serverId + "|" + toolName + "|" + schema);
    }

    private static int rank(String level) {
      return switch (level == null ? "" : level.toUpperCase(java.util.Locale.ROOT)) {
        case "LOW" -> 0;
        case "MEDIUM" -> 1;
        default -> 2;
      };
    }
  }
}
