package dev.workbench.framework.workflow.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 候选运行计划 v1/v2 的构造契约：v1 不得携带 v2 字段，v2 必须声明范围与尝试上限。 */
class CandidateRunPlanV2Test {
  private static CandidateRunPlan.Node node() {
    return new CandidateRunPlan.Node(
        "analyze",
        "分析",
        "WORKER",
        new dev.workbench.framework.agent.definition.AgentDefinitionRef("analyst", 1),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of());
  }

  private static String sha() {
    return "a".repeat(64);
  }

  @Test
  void v2CarriesScopeAndMaxAttempts() {
    var plan = new CandidateRunPlan(2, sha(), List.of(node()), List.of(), "TEXT_ONLY", 1);
    assertEquals("TEXT_ONLY", plan.scopeType());
    assertEquals(1, plan.maxAttempts());
  }

  @Test
  void v1CannotSmuggleV2Fields() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new CandidateRunPlan(2, sha(), List.of(node()), List.of(), null, 2));
    assertThrows(
        IllegalArgumentException.class,
        () -> new CandidateRunPlan(2, sha(), List.of(node()), List.of(), "WORKSPACE_READ_ONLY", 3));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CandidateRunPlan(
                1, sha(), List.of(node()), List.of(), "WORKSPACE_READ_ONLY", null));
  }

  @Test
  void unknownSchemaVersionIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new CandidateRunPlan(3, sha(), List.of(node()), List.of()));
  }
}
