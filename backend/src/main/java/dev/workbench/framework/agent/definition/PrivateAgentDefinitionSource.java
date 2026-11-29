package dev.workbench.framework.agent.definition;

import dev.workbench.domain.ModelMode;
import java.util.List;
import java.util.Optional;

/**
 * 私有 Agent 定义的只读端口。
 *
 * <p>framework 只消费固定版本的声明与组件快照；存储、归属校验和发布状态由具体模块实现。
 */
public interface PrivateAgentDefinitionSource {
  boolean isPrivateReference(AgentDefinitionRef ref);

  AgentDefinition definition(AgentDefinitionRef ref);

  String fingerprint(AgentDefinitionRef ref);

  Components components(AgentDefinitionRef ref);

  Optional<ModelMode> fixedModelMode(AgentDefinitionRef ref);

  /**
   * 该固定版本是否使用 v2 显式能力清单。
   *
   * <p>v2 的内置工具白名单为空即「授予 0 项」，不能像 v1 那样从私有工具反推只读能力；装配层必须能区分二者。
   */
  default boolean explicitCapabilities(AgentDefinitionRef ref) {
    return false;
  }

  /**
   * 固定版本声明的 MCP 工具子集。
   *
   * @return {@code null} 表示历史 v1 声明（按任务所有者全部已启用工具装配）；空列表表示显式授予 0 项
   */
  default List<McpToolRefSpec> mcpToolRefs(AgentDefinitionRef ref) {
    return null;
  }

  /** 框架层的 MCP 引用快照；不包含任何服务器凭据。 */
  record McpToolRefSpec(
      String serverId,
      String serverSlug,
      String toolName,
      String schemaSha256,
      String riskLevel) {}

  /** 固定版本的 Skill 与 Tool 声明；只用于装配计划，不表示已授权。 */
  record Components(List<PinnedSkill> skills, List<PinnedTool> tools) {
    public Components {
      skills = skills == null ? List.of() : List.copyOf(skills);
      tools = tools == null ? List.of() : List.copyOf(tools);
    }

    public static Components empty() {
      return new Components(List.of(), List.of());
    }
  }

  record PinnedSkill(
      String id,
      int version,
      String name,
      String sha256,
      String guidance,
      String usageNotes,
      String inputContract,
      String outputContract) {}

  record PinnedTool(
      String id,
      int version,
      String name,
      String executorKind,
      String toolName,
      List<String> fileExtensions,
      String sha256,
      dev.workbench.framework.tool.PrivateToolSpec spec) {
    public PinnedTool {
      fileExtensions = fileExtensions == null ? List.of() : List.copyOf(fileExtensions);
    }

    /** 兼容只有 v1 只读声明的历史快照：缺失的 v2 字段按只读低风险补齐。 */
    public PinnedTool(
        String id,
        int version,
        String name,
        String executorKind,
        String toolName,
        List<String> fileExtensions,
        String sha256) {
      this(
          id,
          version,
          name,
          executorKind,
          toolName,
          fileExtensions,
          sha256,
          dev.workbench.framework.tool.PrivateToolSpec.legacy(
              id, name, executorKind, fileExtensions, sha256));
    }
  }
}
