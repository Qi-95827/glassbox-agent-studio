package dev.workbench.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.workbench.app.WorkbenchApplication;
import dev.workbench.studio.BlueprintModels.Budget;
import dev.workbench.studio.BlueprintModels.Draft;
import dev.workbench.studio.BlueprintModels.Edge;
import dev.workbench.studio.BlueprintModels.HandoffContract;
import dev.workbench.studio.BlueprintModels.LaunchRequest;
import dev.workbench.studio.BlueprintModels.Node;
import dev.workbench.studio.BlueprintModels.PublishRequest;
import dev.workbench.store.RunRecordService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.server.ResponseStatusException;

/**
 * 蓝图启动的真实闭环：单事务物化出任务与运行、提交后派发一次，幂等键同参复用、异参冲突。
 *
 * <p>使用 {@code TEXT_ONLY} 蓝图与模拟模型：不创建 Docker、不写工作区、不调用外部模型。
 */
@SpringBootTest(
    classes = WorkbenchApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:studio_blueprint_launch;DB_CLOSE_DELAY=-1",
      "workbench.workspace-root=${java.io.tmpdir}/agent-workbench-studio-launch"
    })
class BlueprintLaunchIntegrationTest {
  @Autowired private BlueprintService blueprints;
  @Autowired private BlueprintLaunchService launches;
  @Autowired private RunRecordService runs;
  @Autowired private dev.workbench.planning.PlanService plans;
  @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;

  private static Node analyst() {
    return new Node(
        "analyze",
        "分析节点",
        "WORKER",
        "analyst",
        "builtin-analyst",
        null,
        List.of(),
        List.of(),
        List.of(),
        new Budget(2, 0),
        null,
        false,
        0,
        0);
  }

  private static Node reviewer() {
    return new Node(
        "review",
        "审查节点",
        "REVIEWER",
        "reviewer",
        "builtin-reviewer",
        null,
        List.of(),
        List.of(),
        List.of(),
        new Budget(2, 0),
        new dev.workbench.studio.BlueprintModels.ModelOverride("mock", null),
        false,
        0,
        0);
  }

  private String publishedBlueprint() {
    var created =
        blueprints.create(
            new Draft(
                "纯文本启动闭环",
                "集成测试",
                "TEXT_ONLY",
                2,
                List.of(analyst(), reviewer()),
                List.of(new Edge("analyze", "review", new HandoffContract(List.of(), "复核"), false)),
                List.of()));
    return blueprints.publish(created.id(), new PublishRequest(created.draftSha256())).blueprintId();
  }

  private static LaunchRequest request(String clientRequestId, String goal) {
    return new LaunchRequest(null, goal, "mock", null, clientRequestId, List.of(), List.of());
  }

  @Test
  void textOnlyBlueprintLaunchesOneRunAndReplaysSameRequestKey() {
    String blueprintId = publishedBlueprint();
    var first = launches.launch(blueprintId, 1, request("launch-key-1", "检查空状态缺陷"));
    assertNotNull(first.runId());
    assertFalse(first.replayed());
    var run = runs.run(first.runId());
    assertNotNull(run.get("STATUS"), "启动必须物化出真实运行行");
    assertEquals(first.taskId(), run.get("TASK_ID"));
    var plan = plans.workflowPlan(first.runId());
    assertEquals(
        dev.workbench.framework.workflow.plan.WorkflowTemplate.Scope.TEXT_ONLY, plan.scope());
    assertEquals(2, plan.maxAttempts(), "蓝图 maxAttempts=2 必须落库并被读回");
    var analyze =
        plans.find(first.runId()).stream()
            .filter(node -> "analyze".equals(node.key()))
            .findFirst()
            .orElseThrow();
    assertEquals(2, analyze.budget().maxModelCalls(), "节点预算必须从运行表读回");
    assertEquals(0, analyze.budget().maxToolCalls());
    String overrideJson =
        jdbc.queryForObject(
            "SELECT model_override_json FROM plan_nodes WHERE run_id = ? AND node_key = 'review'",
            String.class,
            first.runId());
    assertEquals(
        "{\"mode\":\"mock\",\"connectionId\":null}", overrideJson, "节点模型覆盖必须落库");
    Integer contracts =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM plan_edge_contracts WHERE run_id = ?", Integer.class, first.runId());
    assertEquals(1, contracts, "蓝图交接契约必须随计划一起落库");
    String contractSha =
        jdbc.queryForObject(
            "SELECT contract_sha256 FROM plan_edge_contracts WHERE run_id = ?",
            String.class,
            first.runId());
    assertEquals(64, contractSha.length());
    // 执行前守卫必须用同一批边契约重算出 v9 摘要并通过，否则节点认领会被拒绝。
    org.junit.jupiter.api.Assertions.assertDoesNotThrow(
        () -> plans.checkedWorkflowNodes(first.runId(), plan));
    assertEquals(
        blueprintId,
        jdbc.queryForObject(
            "SELECT source_blueprint_id FROM workflow_plans WHERE run_id = ?",
            String.class,
            first.runId()));
    assertEquals(
        1,
        jdbc.queryForObject(
            "SELECT source_blueprint_version FROM workflow_plans WHERE run_id = ?",
            Integer.class,
            first.runId()));
    assertEquals(
        64,
        jdbc.queryForObject(
                "SELECT source_blueprint_sha256 FROM workflow_plans WHERE run_id = ?",
                String.class,
                first.runId())
            .length());

    var replay = launches.launch(blueprintId, 1, request("launch-key-1", "检查空状态缺陷"));
    assertTrue(replay.replayed());
    assertEquals(first.runId(), replay.runId());
  }

  @Test
  void sameRequestKeyWithDifferentGoalIsConflict() {
    String blueprintId = publishedBlueprint();
    launches.launch(blueprintId, 1, request("launch-key-2", "目标 A"));
    var conflict =
        assertThrows(
            ResponseStatusException.class,
            () -> launches.launch(blueprintId, 1, request("launch-key-2", "目标 B")));
    assertEquals(409, conflict.getStatusCode().value());
  }
}
