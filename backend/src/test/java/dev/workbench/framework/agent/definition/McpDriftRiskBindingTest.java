package dev.workbench.framework.agent.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.workbench.framework.tool.CanonicalJson;
import dev.workbench.infrastructure.mcp.McpToolProvider;
import dev.workbench.persistence.entity.UserMcpServerEntity;
import dev.workbench.persistence.entity.UserMcpToolEntity;
import org.junit.jupiter.api.Test;

/** MCP 规格漂移进入风险与摘要：漂移即抬升 HIGH，且规格摘要为空强制重新审批。 */
class McpDriftRiskBindingTest {
  private static McpToolProvider.Binding binding(
      String currentSchema, String currentRisk, String pinnedSchema, String pinnedRisk) {
    var server = mock(UserMcpServerEntity.class);
    when(server.getId()).thenReturn("srv-1");
    when(server.getSlug()).thenReturn("notes");
    var tool = mock(UserMcpToolEntity.class);
    when(tool.getName()).thenReturn("create");
    when(tool.getRiskLevel()).thenReturn(currentRisk);
    when(tool.getInputSchemaJson()).thenReturn(currentSchema);
    var pinned = new PrivateAgentDefinitionSource.McpToolRefSpec("srv-1", "notes", "create", pinnedSchema, pinnedRisk);
    return new McpToolProvider.Binding(server, tool, pinned);
  }

  @Test
  void schemaDriftForcesHighRiskAndEmptySpecDigest() {
    var drifted = binding("{\"type\":\"object\"}", "LOW", "a".repeat(64), "LOW");
    assertTrue(drifted.schemaDrifted());
    assertEquals("HIGH", drifted.riskLevel(), "漂移必须抬升到 HIGH，不能沿用低风险");
    assertEquals("", drifted.specSha256(), "漂移后摘要为空，审批必须重建");
  }

  @Test
  void unchangedSchemaKeepsPinnedRiskAsLowerBound() {
    String schema = "{\"type\":\"object\"}";
    var binding =
        binding(schema, "LOW", CanonicalJson.sha256(schema), "MEDIUM");
    assertFalse(binding.schemaDrifted());
    assertEquals("MEDIUM", binding.riskLevel(), "固定风险是下限，不允许重探测降级");
    assertEquals(CanonicalJson.sha256(schema), binding.specSha256());
  }
}
