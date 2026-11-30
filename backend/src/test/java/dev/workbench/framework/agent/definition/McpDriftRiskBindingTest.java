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
  void schemaDriftForcesHighRiskAndFreshLiveSpecDigest() {
    var drifted = binding("{\"type\":\"object\"}", "LOW", "a".repeat(64), "LOW");
    assertTrue(drifted.schemaDrifted());
    assertEquals("HIGH", drifted.riskLevel(), "漂移必须抬升到 HIGH，不能沿用低风险");
    assertFalse(drifted.specSha256().isBlank(), "漂移后仍必须给出实时摘要，不能退化为空串");
    assertEquals(
        CanonicalJson.sha256(
            "srv-1|create|" + CanonicalJson.sha256("{\"type\":\"object\"}")),
        drifted.specSha256());
  }

  @Test
  void missingSchemaYieldsBlankSpecDigestToBlockApprovalReuse() {
    var unreadable = binding(null, "HIGH", "a".repeat(64), "LOW");
    assertTrue(unreadable.schemaSha256().isEmpty());
    assertEquals("", unreadable.specSha256(), "缺失 schema 时不得伪造稳定指纹");
  }

  @Test
  void explicitJsonNullAndNonObjectSchemaYieldBlankSpecDigestAndHighRisk() {
    for (String badSchema :
        new String[] {"null", "  null  ", "[]", "123", "\"object\"", "{broken", "{} trailing"}) {
      var invalid = binding(badSchema, "LOW", "a".repeat(64), "LOW");
      assertTrue(invalid.schemaSha256().isEmpty(), "非法/空值 schema 必须返回空 schemaSha256: " + badSchema);
      assertEquals("", invalid.specSha256(), "非法/空值 schema 不得生成非空 specSha256: " + badSchema);
      assertTrue(invalid.schemaDrifted(), "相对已固定摘要必须判为漂移: " + badSchema);
      assertEquals("HIGH", invalid.riskLevel(), "schema 失效必须抬升到 HIGH: " + badSchema);
    }
  }

  @Test
  void unchangedSchemaKeepsPinnedRiskAsLowerBound() {
    String schema = "{\"type\":\"object\"}";
    var binding =
        binding(schema, "LOW", CanonicalJson.sha256(schema), "MEDIUM");
    assertFalse(binding.schemaDrifted());
    assertEquals("MEDIUM", binding.riskLevel(), "固定风险是下限，不允许重探测降级");
    assertEquals(
        CanonicalJson.sha256("srv-1|create|" + CanonicalJson.sha256(schema)),
        binding.specSha256());
  }
}
