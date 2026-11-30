package dev.workbench.privateagent;

import dev.workbench.domain.AgentRole;
import dev.workbench.domain.ToolKind;
import dev.workbench.framework.agent.definition.AgentDefinitionRef;
import dev.workbench.framework.tool.EffectiveToolGrant;
import dev.workbench.framework.tool.PrivateToolGrants;
import dev.workbench.framework.tool.PrivateToolSpec;
import dev.workbench.framework.tool.ToolContracts;
import dev.workbench.infrastructure.mcp.McpToolAdmission;
import dev.workbench.persistence.entity.PrivateAgentVersionEntity;
import dev.workbench.persistence.entity.PrivateToolVersionEntity;
import dev.workbench.persistence.repository.PrivateToolVersionRepository;
import dev.workbench.privateagent.PrivateComponentModels.CroppedView;
import dev.workbench.privateagent.PrivateComponentModels.GrantView;
import dev.workbench.privateagent.PrivateComponentModels.PreviewRequest;
import dev.workbench.privateagent.PrivateComponentModels.PreviewView;
import dev.workbench.privateagent.PrivateComponentModels.RecipeView;
import dev.workbench.privateagent.PrivateComponentModels.ToolRecipe;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

/**
 * 私有 Agent 工坊的只读服务：同源权限漏斗预览与无密钥配方。
 *
 * <p>预览不是「另算一遍」：它调用与运行期相同的 {@link PrivateToolGrants#resolve} 与
 * {@link PrivateToolSpec#decide}，因此页面展示的授予、裁剪与运行装配完全同源。
 */
@Service
public class PrivateAgentStudioService {
  private final PrivateAgentCatalog catalog;
  private final PrivateAgentService agents;
  private final PrivateToolConfigService tools;
  private final PrivateToolVersionRepository toolVersions;
  private final dev.workbench.infrastructure.mcp.McpToolProvider mcpProvider;
  private final dev.workbench.domain.ExecutionScopeResolver scopes;

  public PrivateAgentStudioService(
      PrivateAgentCatalog catalog,
      PrivateAgentService agents,
      PrivateToolConfigService tools,
      PrivateToolVersionRepository toolVersions,
      dev.workbench.infrastructure.mcp.McpToolProvider mcpProvider,
      dev.workbench.domain.ExecutionScopeResolver scopes) {
    this.catalog = catalog;
    this.agents = agents;
    this.tools = tools;
    this.toolVersions = toolVersions;
    this.mcpProvider = mcpProvider;
    this.scopes = scopes;
  }

  /**
   * 同源漏斗预览。
   *
   * <p>预览只使用请求里的节点读取/写入集合与角色；它不写库、不注册工具、不解密任何凭据。
   */
  public PreviewView preview(String ownerScopeKey, PreviewRequest request) {
    if (request == null || request.agentId() == null || request.agentId().isBlank())
      throw new IllegalArgumentException("预览必须指定 Agent。");
    var ref =
        catalog.manualReference(ownerScopeKey, request.agentId(), request.version());
    var version = catalog.version(ownerScopeKey, ref);
    AgentRole role =
        request.permissionRole() == null || request.permissionRole().isBlank()
            ? AgentRole.valueOf(version.getPermissionRole())
            : AgentRole.valueOf(request.permissionRole().strip().toUpperCase(Locale.ROOT));
    if (!role.name().equals(version.getPermissionRole()))
      throw new IllegalArgumentException("预览角色与固定版本的权限类别不一致。");
    List<String> readPaths = normalize(request.readPaths());
    List<String> writePaths = normalize(request.writePaths());
    if (!readPaths.containsAll(writePaths))
      throw new IllegalArgumentException("写入范围必须属于读取范围。");
    var grants = new ArrayList<GrantView>();
    var cropped = new ArrayList<CroppedView>();
    var notes = new ArrayList<String>();
    if (catalog.isV2(version)) {
      for (var kind : builtinKinds(catalog.builtinTools(version))) {
        boolean writes = kind == ToolKind.WORKSPACE_WRITE;
        int files = writes ? writePaths.size() : readPaths.size();
        if (writes && writePaths.isEmpty()) {
          cropped.add(
              new CroppedView(
                  kind.name(), "BUILTIN", "builtin:" + kind.name(), "NO_WRITE_SCOPE",
                  "节点没有写入授权，内置写入工具被裁剪。"));
          continue;
        }
        if (!writes && kind != ToolKind.SIMULATED_INSPECTION && readPaths.isEmpty()) {
          cropped.add(
              new CroppedView(
                  kind.name(), "BUILTIN", "builtin:" + kind.name(), "NO_READ_SCOPE",
                  "节点没有读取授权，内置文件工具被裁剪。"));
          continue;
        }
        try {
          grants.add(
              new GrantView(
                  kind.name(),
                  EffectiveToolGrant.SOURCE_BUILTIN,
                  "builtin:" + kind.name(),
                  ToolContracts.versionFor(kind, files),
                  kind.name(),
                  ToolContracts.effectFor(kind).name(),
                  "LOW",
                  "",
                  writes ? writePaths : readPaths,
                  List.of()));
        } catch (IllegalArgumentException e) {
          cropped.add(
              new CroppedView(
                  kind.name(), "BUILTIN", "builtin:" + kind.name(), "NO_MATCHING_SCOPE", e.getMessage()));
        }
      }
    } else {
      notes.add("该版本是 private-agent-v1：内置能力按历史规则从角色推导，预览只展示私有工具。");
    }
    var resolution = catalog.grants(version, role, readPaths, writePaths);
    for (var grant : resolution.granted())
      grants.add(
          new GrantView(
              grant.exposedName(),
              grant.sourceKind(),
              grant.sourceId(),
              grant.sourceVersion(),
              grant.kind().name(),
              grant.effect().name(),
              grant.minimumRiskLevel().name(),
              grant.specSha256(),
              grant.allowedPaths(),
              grant.allowedExtensions()));
    for (var crop : resolution.cropped())
      cropped.add(
          new CroppedView(
              crop.exposedName(), crop.sourceKind(), crop.sourceId(), crop.reasonCode(), crop.reason()));
    var mcpRefs = catalog.mcpToolRefs(version);
    var requested = request.mcpToolNames();
    if (mcpRefs == null) {
      if (requested != null && !requested.isEmpty())
        notes.add("该版本是 private-agent-v1：MCP 工具按任务所有者全部已启用工具装配，不能逐个裁剪。");
    } else {
      // 与运行期共用同一实时绑定解析：按 serverId + toolName 读取当前启用状态、实时风险与漂移。
      var liveBindings =
          mcpProvider.bindingsForOwner(
              scopes.current().ownerScopeKey(),
              mcpRefs.stream()
                  .map(
                      mcpRef ->
                          new dev.workbench.framework.agent.definition.PrivateAgentDefinitionSource.McpToolRefSpec(
                              mcpRef.serverId(),
                              mcpRef.serverSlug(),
                              mcpRef.toolName(),
                              mcpRef.pinnedSchemaSha256(),
                              mcpRef.pinnedRiskLevel()))
                  .toList());
      var byServerId = new java.util.HashMap<String, dev.workbench.infrastructure.mcp.McpToolProvider.Binding>();
      var byServerSlug = new java.util.HashMap<String, dev.workbench.infrastructure.mcp.McpToolProvider.Binding>();
      for (var binding : liveBindings) {
        byServerId.put(binding.server().getId() + "::" + binding.tool().getName(), binding);
        byServerSlug.put(binding.server().getSlug() + "::" + binding.tool().getName(), binding);
      }
      for (var refSpec : mcpRefs) {
        String exposedName = "mcp::" + refSpec.serverSlug() + "::" + refSpec.toolName();
        if (requested != null && !requested.isEmpty() && !requested.contains(refSpec.toolName())) {
          cropped.add(
              new CroppedView(
                  exposedName,
                  EffectiveToolGrant.SOURCE_MCP,
                  refSpec.serverId(),
                  "MCP_NOT_SELECTED",
                  "本次运行未勾选该 MCP 工具。"));
          continue;
        }
        // 固定 serverId 只按 ID 查找，绝不回退同 slug 替代服务器；无 ID 的历史引用才按 slug 兼容。
        var live =
            refSpec.serverId() != null && !refSpec.serverId().isBlank()
                ? byServerId.get(refSpec.serverId() + "::" + refSpec.toolName())
                : byServerSlug.get(refSpec.serverSlug() + "::" + refSpec.toolName());
        if (live == null) {
          cropped.add(
              new CroppedView(
                  exposedName,
                  EffectiveToolGrant.SOURCE_MCP,
                  refSpec.serverId(),
                  "MCP_TOOL_UNAVAILABLE",
                  "该 MCP 工具已被禁用或删除，本次运行不会装配。"));
          continue;
        }
        String sourceServerId = live.server().getId();
        String risk = live.riskLevel();
        var admission = McpToolAdmission.decide(role, risk);
        if (!admission.allowed()) {
          cropped.add(
              new CroppedView(
                  exposedName,
                  EffectiveToolGrant.SOURCE_MCP,
                  sourceServerId,
                  admission.reasonCode(),
                  admission.reason()));
          continue;
        }
        if (live.schemaDrifted()) notes.add("MCP 工具规格已漂移，运行期审批必须重新发起：" + exposedName);
        grants.add(
            new GrantView(
                exposedName,
                EffectiveToolGrant.SOURCE_MCP,
                sourceServerId,
                1,
                ToolKind.MCP.name(),
                "WRITE",
                risk == null ? "HIGH" : risk,
                live.specSha256() == null ? "" : live.specSha256(),
                List.of(),
                List.of()));
      }
    }
    return new PreviewView(
        request.agentId(),
        version.getVersion(),
        role.name(),
        version.getSpecSha256(),
        grants,
        cropped,
        notes);
  }

  /**
   * 无密钥配方：只读导出固定版本的声明、工具摘要与凭据版本号。
   *
   * <p>绝不读取 {@code private_tool_secret_versions.encrypted_secret_json} 的明文；摘要来自掩码列。
   */
  public RecipeView recipe(String ownerScopeKey, String agentId, int version) {
    var ref = new AgentDefinitionRef(PrivateAgentCatalog.PREFIX + agentId, version);
    var row = catalog.version(ownerScopeKey, ref);
    var components = catalog.components(row);
    var toolRecipes =
        new ArrayList<ToolRecipe>();
    for (var pinned : components.tools()) {
      PrivateToolVersionEntity toolRow =
          toolVersions.findByToolIdAndVersion(pinned.id(), pinned.version()).orElse(null);
      if (toolRow == null) {
        toolRecipes.add(
            new ToolRecipe(
                pinned.id(),
                pinned.version(),
                pinned.name(),
                pinned.spec().executorKind(),
                pinned.spec().riskLevel(),
                pinned.fileExtensions(),
                pinned.sha256(),
                null,
                null,
                null,
                pinned.spec().secretVersion(),
                null));
        continue;
      }
      var spec = tools.specOf(toolRow);
      toolRecipes.add(
          new ToolRecipe(
              pinned.id(),
              pinned.version(),
              pinned.name(),
              spec.executorKind(),
              spec.riskLevel(),
              spec.fileExtensions(),
              spec.specSha256(),
              spec.http() == null ? null : spec.http().origin(),
              spec.http() == null ? null : spec.http().method(),
              spec.http() == null ? null : spec.http().pathTemplate(),
              spec.secretVersion(),
              spec.secretVersion() == null
                  ? null
                  : "凭据版本 v" + spec.secretVersion() + "（密文不导出）"));
    }
    var notes = new ArrayList<String>();
    notes.add("配方不包含任何凭据密文或明文；凭据只在运行期按版本号校验后解密。");
    if (catalog.isV2(row))
      notes.add("该版本是 private-agent-v2：内置工具白名单为空即授予 0 项。");
    else notes.add("该版本是 private-agent-v1：内置能力按历史规则从角色推导。");
    return new RecipeView(
        agentId,
        row.getVersion(),
        row.getName(),
        row.getSpecProtocol(),
        row.getSpecSha256(),
        row.getPermissionRole(),
        row.getModelStrategy(),
        row.getModelMode(),
        row.getResponsibility(),
        row.getOutputRequirements(),
        catalog.builtinTools(row),
        components.skills().stream()
            .map(
                skill ->
                    new PrivateComponentModels.PinnedSkill(
                        skill.id(),
                        skill.version(),
                        skill.name(),
                        skill.sha256(),
                        skill.guidance(),
                        skill.usageNotes(),
                        skill.inputContract(),
                        skill.outputContract()))
            .toList(),
        components.tools().stream()
            .map(
                tool ->
                    new PrivateComponentModels.PinnedTool(
                        tool.id(),
                        tool.version(),
                        tool.name(),
                        tool.spec().executorKind(),
                        tool.toolName(),
                        tool.fileExtensions(),
                        tool.sha256(),
                        tool.spec().specProtocol(),
                        tool.spec().riskLevel(),
                        tool.spec().configJson(),
                        tool.spec().secretVersion()))
            .toList(),
        catalog.mcpToolRefs(row),        catalog.defaultBudget(row),
        catalog.promptSections(row),
        toolRecipes,
        notes);
  }

  private static List<String> normalize(List<String> paths) {
    if (paths == null) return List.of();
    return paths.stream()
        .filter(path -> path != null && !path.isBlank())
        .map(String::strip)
        .distinct()
        .toList();
  }

  private static List<ToolKind> builtinKinds(List<String> names) {
    var result = new ArrayList<ToolKind>();
    for (String name : names) {
      switch (name.strip().toUpperCase(Locale.ROOT)) {
        case "WORKSPACE_READ" -> result.add(ToolKind.WORKSPACE_READ);
        case "WORKSPACE_SEARCH" -> result.add(ToolKind.WORKSPACE_SEARCH);
        case "WORKSPACE_WRITE" -> result.add(ToolKind.WORKSPACE_WRITE);
        case "SIMULATED_INSPECTION" -> result.add(ToolKind.SIMULATED_INSPECTION);
        case "KNOWLEDGE_SEARCH" -> result.add(ToolKind.KNOWLEDGE_SEARCH);
        case "CONTEXT_ARTIFACT_READ" -> result.add(ToolKind.CONTEXT_ARTIFACT_READ);
        default -> throw new IllegalArgumentException("未知内置工具：" + name);
      }
    }
    return List.copyOf(result);
  }
}
