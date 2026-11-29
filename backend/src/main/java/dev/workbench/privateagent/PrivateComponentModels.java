package dev.workbench.privateagent;

import java.util.List;
import java.util.Map;

/** 私有 Skill、工具和 Agent 的公开 DTO；记录字段名即 HTTP JSON 字段名。 */
public final class PrivateComponentModels {
  private PrivateComponentModels() {}

  public record SkillRequest(
      String name,
      String summary,
      String usageNotes,
      String inputContract,
      String outputContract,
      String contentMd) {}

  /**
   * 私有工具声明。
   *
   * <p>v1 只有名/描述/执行器/扩展名；v2 额外冻结协议、风险、配置与凭据。{@code secretJson} 是明文凭据，
   * 只在请求体内出现一次，服务端立即加密落库并只返回掩码摘要。
   */
  public record ToolRequest(
      String name,
      String description,
      String executorKind,
      List<String> fileExtensions,
      String specProtocol,
      String riskLevel,
      String configJson,
      String secretJson,
      String secretMaskedSummary) {
    /** 兼容既有四参调用：按 v1 只读声明保存。 */
    public ToolRequest(
        String name, String description, String executorKind, List<String> fileExtensions) {
      this(name, description, executorKind, fileExtensions, null, null, null, null, null);
    }
  }

  public record ComponentRef(String id, Integer version) {}

  /** MCP 工具引用：固定到服务器 + 工具名，并冻结 schema 摘要与风险快照。 */
  public record McpToolRef(
      String serverId,
      String serverSlug,
      String toolName,
      String pinnedSchemaSha256,
      String pinnedRiskLevel) {}

  /** 节点/Agent 默认预算；字段可空表示回退到系统默认。 */
  public record BudgetSpec(Integer maxModelCalls, Integer maxToolCalls) {}

  public record AgentRequest(
      String name,
      String description,
      String responsibility,
      String outputRequirements,
      String permissionRole,
      Boolean recommendable,
      String modelMode,
      List<ComponentRef> skills,
      List<ComponentRef> tools,
      String modelStrategy,
      String specProtocol,
      List<String> builtinTools,
      List<McpToolRef> mcpTools,
      BudgetSpec defaultBudget,
      Map<String, String> promptSections) {
    /** 兼容旧客户端：未填写时继承任务模型策略。 */
    public AgentRequest(
        String name,
        String description,
        String responsibility,
        String outputRequirements,
        String permissionRole,
        Boolean recommendable,
        String modelMode,
        List<ComponentRef> skills,
        List<ComponentRef> tools) {
      this(
          name,
          description,
          responsibility,
          outputRequirements,
          permissionRole,
          recommendable,
          modelMode,
          skills,
          tools,
          "INHERIT_TASK",
          null,
          null,
          null,
          null,
          null);
    }

    /** 兼容带模型策略的旧调用。 */
    public AgentRequest(
        String name,
        String description,
        String responsibility,
        String outputRequirements,
        String permissionRole,
        Boolean recommendable,
        String modelMode,
        List<ComponentRef> skills,
        List<ComponentRef> tools,
        String modelStrategy) {
      this(
          name,
          description,
          responsibility,
          outputRequirements,
          permissionRole,
          recommendable,
          modelMode,
          skills,
          tools,
          modelStrategy,
          null,
          null,
          null,
          null,
          null);
    }
  }

  public record SkillView(
      String id,
      String name,
      String summary,
      String usageNotes,
      String inputContract,
      String outputContract,
      String contentMd,
      String status,
      int currentVersion,
      boolean draftChanged,
      String archivedAt,
      String updatedAt) {}

  public record ToolView(
      String id,
      String name,
      String description,
      String executorKind,
      String executorLabel,
      List<String> fileExtensions,
      String status,
      int currentVersion,
      boolean draftChanged,
      String archivedAt,
      String updatedAt,
      String specProtocol,
      String riskLevel,
      String configJson,
      Integer secretVersion,
      String secretMaskedSummary,
      String targetOrigin,
      String method) {
    /** 兼容既有构造：按 v1 只读工具展示。 */
    public ToolView(
        String id,
        String name,
        String description,
        String executorKind,
        String executorLabel,
        List<String> fileExtensions,
        String status,
        int currentVersion,
        boolean draftChanged,
        String archivedAt,
        String updatedAt) {
      this(
          id,
          name,
          description,
          executorKind,
          executorLabel,
          fileExtensions,
          status,
          currentVersion,
          draftChanged,
          archivedAt,
          updatedAt,
          "private-tool-v1",
          "LOW",
          null,
          null,
          null,
          null,
          null);
    }
  }

  public record PinnedSkill(
      String id,
      int version,
      String name,
      String sha256,
      String guidance,
      String usageNotes,
      String inputContract,
      String outputContract) {}

  public record PinnedTool(
      String id,
      int version,
      String name,
      String executorKind,
      String toolName,
      List<String> fileExtensions,
      String sha256,
      String specProtocol,
      String riskLevel,
      String configJson,
      Integer secretVersion) {
    /** 兼容 v1 快照：只有只读执行器、低风险、无配置与凭据。 */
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
          "private-tool-v1",
          "LOW",
          null,
          null);
    }
  }

  public record AgentView(
      String id,
      String name,
      String description,
      String responsibility,
      String outputRequirements,
      String permissionRole,
      boolean recommendable,
      String modelMode,
      String modelStrategy,
      List<ComponentRef> skills,
      List<ComponentRef> tools,
      String status,
      int currentVersion,
      boolean draftChanged,
      String archivedAt,
      String updatedAt,
      String definitionRef,
      String specSha256,
      String specProtocol,
      List<String> builtinTools,
      List<McpToolRef> mcpTools,
      BudgetSpec defaultBudget,
      Map<String, String> promptSections) {
    /** 兼容既有构造：只暴露 v1 字段。 */
    public AgentView(
        String id,
        String name,
        String description,
        String responsibility,
        String outputRequirements,
        String permissionRole,
        boolean recommendable,
        String modelMode,
        String modelStrategy,
        List<ComponentRef> skills,
        List<ComponentRef> tools,
        String status,
        int currentVersion,
        boolean draftChanged,
        String archivedAt,
        String updatedAt,
        String definitionRef,
        String specSha256) {
      this(
          id,
          name,
          description,
          responsibility,
          outputRequirements,
          permissionRole,
          recommendable,
          modelMode,
          modelStrategy,
          skills,
          tools,
          status,
          currentVersion,
          draftChanged,
          archivedAt,
          updatedAt,
          definitionRef,
          specSha256,
          "private-agent-v1",
          List.of(),
          List.of(),
          null,
          Map.of());
    }
  }

  public record AgentVersionView(
      int version,
      String name,
      String description,
      String permissionRole,
      boolean recommendable,
      String modelMode,
      String modelStrategy,
      List<PinnedSkill> skills,
      List<PinnedTool> tools,
      String specSha256,
      String createdAt,
      String specProtocol,
      List<String> builtinTools,
      List<McpToolRef> mcpTools,
      BudgetSpec defaultBudget,
      Map<String, String> promptSections) {
    /** 兼容既有构造。 */
    public AgentVersionView(
        int version,
        String name,
        String description,
        String permissionRole,
        boolean recommendable,
        String modelMode,
        String modelStrategy,
        List<PinnedSkill> skills,
        List<PinnedTool> tools,
        String specSha256,
        String createdAt) {
      this(
          version,
          name,
          description,
          permissionRole,
          recommendable,
          modelMode,
          modelStrategy,
          skills,
          tools,
          specSha256,
          createdAt,
          "private-agent-v1",
          List.of(),
          List.of(),
          null,
          Map.of());
    }
  }

  public record Draft(
      String name,
      String description,
      String responsibility,
      String outputRequirements,
      String permissionRole,
      boolean recommendable,
      String modelMode,
      String modelStrategy,
      List<String> openQuestions,
      List<ComponentRef> suggestedSkills,
      List<ComponentRef> suggestedTools) {
    public Draft {
      openQuestions = openQuestions == null ? List.of() : List.copyOf(openQuestions);
      suggestedSkills = suggestedSkills == null ? List.of() : List.copyOf(suggestedSkills);
      suggestedTools = suggestedTools == null ? List.of() : List.copyOf(suggestedTools);
    }

    /** 兼容旧调用，未指定时继承任务模型策略且不预选组件。 */
    public Draft(
        String name,
        String description,
        String responsibility,
        String outputRequirements,
        String permissionRole,
        boolean recommendable,
        String modelMode,
        List<String> openQuestions) {
      this(
          name,
          description,
          responsibility,
          outputRequirements,
          permissionRole,
          recommendable,
          modelMode,
          "INHERIT_TASK",
          openQuestions,
          List.of(),
          List.of());
    }

    public Draft(
        String name,
        String description,
        String responsibility,
        String outputRequirements,
        String permissionRole,
        boolean recommendable,
        String modelMode,
        String modelStrategy,
        List<String> openQuestions) {
      this(
          name,
          description,
          responsibility,
          outputRequirements,
          permissionRole,
          recommendable,
          modelMode,
          modelStrategy,
          openQuestions,
          List.of(),
          List.of());
    }
  }

  /** 模型只返回可见组件代号，由服务端解析成当前账号的稳定 ID 和发布版本。 */
  public record ModelDraft(
      String name,
      String description,
      String responsibility,
      String outputRequirements,
      String permissionRole,
      Boolean recommendable,
      String modelStrategy,
      String modelMode,
      List<String> openQuestions,
      List<String> skillRefs,
      List<String> toolRefs) {}

  /** 同源权限漏斗预览请求：与运行期使用同一份节点授权与角色。 */
  public record PreviewRequest(
      String agentId,
      Integer version,
      String permissionRole,
      List<String> readPaths,
      List<String> writePaths,
      List<String> mcpToolNames) {}

  /** 预览结果：逐项给出已授予契约与裁剪原因，不返回任何密文。 */
  public record PreviewView(
      String agentId,
      int version,
      String permissionRole,
      String specSha256,
      List<GrantView> granted,
      List<CroppedView> cropped,
      List<String> notes) {
    public PreviewView {
      granted = granted == null ? List.of() : List.copyOf(granted);
      cropped = cropped == null ? List.of() : List.copyOf(cropped);
      notes = notes == null ? List.of() : List.copyOf(notes);
    }
  }

  public record GrantView(
      String exposedName,
      String sourceKind,
      String sourceId,
      int sourceVersion,
      String kind,
      String effect,
      String minimumRiskLevel,
      String specSha256,
      List<String> allowedPaths,
      List<String> allowedExtensions) {}

  public record CroppedView(
      String exposedName, String sourceKind, String sourceId, String reasonCode, String reason) {}

  /** 无密钥配方：只读导出固定版本的声明与摘要，绝不含任何凭据密文或明文。 */
  public record RecipeView(
      String agentId,
      int version,
      String name,
      String specProtocol,
      String specSha256,
      String permissionRole,
      String modelStrategy,
      String modelMode,
      String responsibility,
      String outputRequirements,
      List<String> builtinTools,
      List<PinnedSkill> skills,
      List<PinnedTool> tools,
      List<McpToolRef> mcpTools,
      BudgetSpec defaultBudget,
      Map<String, String> promptSections,
      List<ToolRecipe> toolRecipes,
      List<String> notes) {
    public RecipeView {
      builtinTools = builtinTools == null ? List.of() : List.copyOf(builtinTools);
      skills = skills == null ? List.of() : List.copyOf(skills);
      tools = tools == null ? List.of() : List.copyOf(tools);
      mcpTools = mcpTools == null ? List.of() : List.copyOf(mcpTools);
      promptSections = promptSections == null ? Map.of() : Map.copyOf(promptSections);
      toolRecipes = toolRecipes == null ? List.of() : List.copyOf(toolRecipes);
      notes = notes == null ? List.of() : List.copyOf(notes);
    }
  }

  /** 单个工具的配方行；HTTP 工具只暴露 origin 与方法，凭据仅给版本号。 */
  public record ToolRecipe(
      String id,
      int version,
      String name,
      String executorKind,
      String riskLevel,
      List<String> fileExtensions,
      String specSha256,
      String origin,
      String method,
      String pathTemplate,
      Integer secretVersion,
      String secretMaskedSummary) {}
}
