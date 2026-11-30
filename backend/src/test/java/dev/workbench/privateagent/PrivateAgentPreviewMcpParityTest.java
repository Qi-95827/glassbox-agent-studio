package dev.workbench.privateagent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.workbench.domain.AgentRole;
import dev.workbench.domain.ExecutionScope;
import dev.workbench.domain.ExecutionScopeResolver;
import dev.workbench.framework.tool.PrivateToolGrants;
import dev.workbench.infrastructure.mcp.McpToolAdmission;
import dev.workbench.infrastructure.mcp.McpToolProvider;
import dev.workbench.persistence.entity.PrivateAgentVersionEntity;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 预览与运行期同源：MCP 风险/漂移必须来自同一实时绑定解析，不得使用静态固定风险。
 *
 * <p>这里用同一 {@link McpToolAdmission} 的裁定与预览裁剪码逐项比对，保证两边结论一致。
 */
class PrivateAgentPreviewMcpParityTest {
  private final PrivateAgentCatalog catalog = mock(PrivateAgentCatalog.class);
  private final PrivateAgentService agents = mock(PrivateAgentService.class);
  private final PrivateToolConfigService tools = mock(PrivateToolConfigService.class);
  private final dev.workbench.persistence.repository.PrivateToolVersionRepository versions =
      mock(dev.workbench.persistence.repository.PrivateToolVersionRepository.class);
  private final McpToolProvider provider = mock(McpToolProvider.class);
  private final ExecutionScopeResolver scopes = mock(ExecutionScopeResolver.class);
  private final PrivateAgentStudioService service =
      new PrivateAgentStudioService(catalog, agents, tools, versions, provider, scopes);

  private void version() {
    var version = mock(PrivateAgentVersionEntity.class);
    when(catalog.manualReference(any(), any(), any()))
        .thenReturn(mock(dev.workbench.framework.agent.definition.AgentDefinitionRef.class));
    when(catalog.version(any(), any())).thenReturn(version);
    when(version.getPermissionRole()).thenReturn("ANALYST");
    when(version.getVersion()).thenReturn(1);
    when(version.getSpecSha256()).thenReturn("spec-sha");
    when(catalog.isV2(version)).thenReturn(true);
    when(catalog.builtinTools(version)).thenReturn(List.of());
    when(catalog.grants(any(), any(), any(), any()))
        .thenReturn(new PrivateToolGrants.Resolution(List.of(), List.of()));
    when(catalog.mcpToolRefs(version))
        .thenReturn(
            List.of(
                new PrivateComponentModels.McpToolRef(
                    "srv-1", "notes", "create", "a".repeat(64), "LOW")));
    when(scopes.current()).thenReturn(ExecutionScope.LOCAL);
  }

  private McpToolProvider.Binding binding(String risk, boolean drifted, String specSha) {
    var server = mock(dev.workbench.persistence.entity.UserMcpServerEntity.class);
    when(server.getId()).thenReturn("srv-1");
    when(server.getSlug()).thenReturn("notes");
    var tool = mock(dev.workbench.persistence.entity.UserMcpToolEntity.class);
    when(tool.getName()).thenReturn("create");
    var result = mock(McpToolProvider.Binding.class);
    when(result.server()).thenReturn(server);
    when(result.tool()).thenReturn(tool);
    when(result.riskLevel()).thenReturn(risk);
    when(result.schemaDrifted()).thenReturn(drifted);
    when(result.specSha256()).thenReturn(specSha);
    return result;
  }

  private PrivateComponentModels.PreviewView preview() {
    return service.preview(
        "LOCAL",
        new PrivateComponentModels.PreviewRequest(
            "agent-1", 1, null, List.of(), List.of(), List.of()));
  }

  @Test
  void previewUsesLiveHighRiskAndMatchesAdmissionDecision() {
    version();
    var live = binding("HIGH", false, "b".repeat(64));
    when(provider.bindingsForOwner(any(), any())).thenReturn(List.of(live));
    var view = preview();
    assertTrue(view.granted().isEmpty(), "ANALYST 不得获得 HIGH 风险 MCP 工具");
    var expected = McpToolAdmission.decide(AgentRole.ANALYST, "HIGH");
    assertTrue(
        view.cropped().stream().anyMatch(crop -> expected.reasonCode().equals(crop.reasonCode())),
        "预览裁剪码必须与同一准入函数一致：" + view.cropped());
  }

  @Test
  void schemaDriftRaisesRiskToHighInPreview() {
    version();
    // 库内固定风险是 LOW，但实时 schema 漂移必须按 HIGH 裁定。
    var live = binding("HIGH", true, "");
    when(provider.bindingsForOwner(any(), any())).thenReturn(List.of(live));
    var view = preview();
    assertTrue(view.granted().isEmpty(), "漂移必须按 HIGH 拦截");
    var expected = McpToolAdmission.decide(AgentRole.ANALYST, "HIGH");
    assertTrue(
        view.cropped().stream().anyMatch(crop -> expected.reasonCode().equals(crop.reasonCode())));
  }

  @Test
  void fixedServerMissingYieldsNoGrantInPreviewJustLikeRuntime() {
    version();
    when(provider.bindingsForOwner(any(), any())).thenReturn(List.of());
    var view = preview();
    assertTrue(view.granted().isEmpty(), "固定服务器不可用时预览不得装入同名替代服务器");
    assertTrue(
        view.cropped().stream()
            .anyMatch(crop -> "MCP_TOOL_UNAVAILABLE".equals(crop.reasonCode())),
        "预览必须明确标记不可用，而不是静默授予");
  }

  @Test
  void previewGrantCarriesLiveSpecDigestNotPinnedDigest() {
    version();
    var live = binding("LOW", false, "c".repeat(64));
    when(provider.bindingsForOwner(any(), any())).thenReturn(List.of(live));
    var view = preview();
    assertEquals(1, view.granted().size());
    assertEquals("c".repeat(64), view.granted().getFirst().specSha256());
    assertEquals("LOW", view.granted().getFirst().minimumRiskLevel());
  }
}
