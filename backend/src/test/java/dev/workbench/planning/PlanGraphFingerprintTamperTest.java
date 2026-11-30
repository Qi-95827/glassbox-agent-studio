package dev.workbench.planning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.workbench.domain.AgentRole;
import dev.workbench.framework.agent.definition.AgentDefinition;
import dev.workbench.framework.agent.definition.AgentDefinitionCatalog;
import dev.workbench.framework.agent.definition.AgentDefinitionRef;
import dev.workbench.framework.tool.CanonicalJson;
import dev.workbench.framework.workflow.check.SystemCheckRegistry;
import dev.workbench.framework.workflow.plan.CandidateRunPlan;
import dev.workbench.framework.workflow.plan.PlanNode;
import dev.workbench.framework.workflow.plan.PlanNodeKind;
import dev.workbench.framework.workflow.plan.PlanNodeStatus;
import dev.workbench.framework.workflow.plan.WorkflowPlan;
import dev.workbench.framework.workflow.plan.WorkflowTemplate;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** v9 契约正文现场重算：只改库内摘要不改正文也必须被发现。 */
class PlanGraphFingerprintTamperTest {
  private static final String CONTRACT_JSON = "{\"expectedArtifacts\":[],\"summaryHint\":\"复核\"}";

  private final PlanNodeViewMapper views = mock(PlanNodeViewMapper.class);
  private final AgentDefinitionCatalog definitions = mock(AgentDefinitionCatalog.class);
  private final SystemCheckRegistry checks = mock(SystemCheckRegistry.class);
  private final PlanEdgeContractStore contracts = mock(PlanEdgeContractStore.class);
  private final PlanExecutionGuard guard =
      new PlanExecutionGuard(views, definitions, checks, contracts);

  private PlanNode node(UUID runId, UUID planId, String sha) {
    return new PlanNode(
        UUID.randomUUID(),
        runId,
        0,
        AgentRole.ANALYST,
        null,
        PlanNodeStatus.COMPLETED,
        null,
        null,
        null,
        null,
        List.of(),
        new AgentDefinitionRef("builtin-analyst", 1),
        sha,
        planId,
        "analyze",
        "分析",
        "analysis",
        false,
        false,
        null,
        PlanNodeKind.AGENT,
        null,
        null);
  }

  private AgentDefinition definition(AgentDefinitionRef ref) {
    return new AgentDefinition(ref, "分析员", "职责", AgentRole.ANALYST, List.of(), List.of());
  }

  private WorkflowPlan plan(UUID planId, String graphSha) {
    return new WorkflowPlan(
        planId,
        1,
        "plan-candidate",
        1,
        false,
        Instant.now(),
        graphSha,
        null,
        WorkflowTemplate.Scope.TEXT_ONLY,
        null,
        1);
  }

  private void stubViews(String runId, PlanNode node) {
    when(views.specsByNode(runId)).thenReturn(Map.of());
    when(views.bindingsByNode(runId)).thenReturn(Map.of());
    when(views.revisionEdges(runId)).thenReturn(List.of());
    when(views.modelOverridesByKey(runId)).thenReturn(Map.of());
    var definition = definition(node.definitionRef());
    when(definitions.resolve(any())).thenReturn(definition);
    when(definitions.fingerprint(any())).thenReturn(node.definitionSha256());
  }

  @Test
  void tamperedContractBodyIsRejectedEvenIfStoredShaMatches() {
    String runId = UUID.randomUUID().toString();
    String sha = "d".repeat(64);
    var node = node(UUID.fromString(runId), UUID.randomUUID(), sha);
    var plan = plan(node.planVersionId(), "any");
    stubViews(runId, node);
    String storedSha = CanonicalJson.sha256(CONTRACT_JSON);
    when(contracts.list(runId))
        .thenReturn(
            List.of(
                new PlanEdgeContractStore.ContractRow(
                    "analyze",
                    "analyze",
                    "{\"expectedArtifacts\":[],\"summaryHint\":\"被篡改\"}",
                    storedSha)));
    when(contracts.source(anyString())).thenReturn(Map.of());

    var error =
        assertThrows(
            IllegalStateException.class,
            () -> guard.checkedWorkflowNodes(runId, plan, List.of(node), true));
    assertEquals("保存的工作流图与计划版本摘要不一致。", error.getMessage());
  }

  @Test
  void matchingContractBodyPassesFingerprint() {
    String runId = UUID.randomUUID().toString();
    UUID planId = UUID.randomUUID();
    String sha = "d".repeat(64);
    var node = node(UUID.fromString(runId), planId, sha);
    stubViews(runId, node);
    var contract =
        new CandidateRunPlan.EdgeContract(
            "analyze", "analyze", CONTRACT_JSON, CanonicalJson.sha256(CONTRACT_JSON));
    String graphSha =
        PlanGraphFingerprint.fingerprint(
            List.of(node),
            WorkflowTemplate.Scope.TEXT_ONLY,
            null,
            1,
            Map.of(),
            Map.of(),
            List.of(),
            List.of(contract),
            null,
            Map.of());
    when(contracts.list(runId))
        .thenReturn(
            List.of(
                new PlanEdgeContractStore.ContractRow(
                    "analyze", "analyze", CONTRACT_JSON, canonicalSha(CONTRACT_JSON))));
    when(contracts.source(anyString())).thenReturn(Map.of());
    var result = guard.checkedWorkflowNodes(runId, plan(planId, graphSha), List.of(node), true);
    assertEquals(1, result.size());
  }

  private static String canonicalSha(String json) {
    try {
      return CanonicalJson.sha256(
          CanonicalJson.canonical(
              new com.fasterxml.jackson.databind.ObjectMapper(),
              new com.fasterxml.jackson.databind.ObjectMapper().readTree(json)));
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }
}
