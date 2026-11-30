package dev.workbench.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import dev.workbench.workspace.WorkspaceService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.server.ResponseStatusException;

/**
 * 真实工作区（非 mock 授权）下的 Glob 冲突与只读工作区分叉。
 *
 * <p>使用 idea 工作区（真实 git 目录）走 {@code WorkspaceAuthorizationService} 与子表物化，
 * 拒绝路径必须 0 运行；只读运行完成后分叉，逐项核对 v2 语义。
 */
@SpringBootTest(
    classes = WorkbenchApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:studio_workspace_launch;DB_CLOSE_DELAY=-1",
      "workbench.workspace-root=${java.io.tmpdir}/agent-workbench-workspace-launch"
    })
class BlueprintWorkspaceLaunchIntegrationTest {
  @Autowired private BlueprintService blueprints;
  @Autowired private BlueprintLaunchService launches;
  @Autowired private WorkspaceService workspaces;
  @Autowired private RunRecordService runs;
  @Autowired private dev.workbench.planning.PlanService plans;
  @Autowired private dev.workbench.planning.RunForkService forks;
  @Autowired private dev.workbench.orchestration.RunService runService;
  @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
  @Autowired private dev.workbench.privateagent.PrivateComponentService components;
  @Autowired private dev.workbench.privateagent.PrivateAgentCatalog privateAgents;
  @Autowired private dev.workbench.privateagent.PrivateToolConfigService toolConfig;

  private static Node coder(String key, String writePattern) {
    return new Node(
        key,
        "实现 " + key,
        "WORKER",
        "coder",
        "builtin-coder",
        null,
        List.of(writePattern),
        List.of(writePattern),
        List.of(),
        new Budget(2, 2),
        null,
        false,
        0,
        0);
  }

  private static Node reviewer(String key) {
    return new Node(
        key,
        "审查 " + key,
        "REVIEWER",
        "reviewer",
        "builtin-reviewer",
        null,
        List.of(),
        List.of(),
        List.of(),
        new Budget(2, 2),
        null,
        false,
        0,
        0);
  }

  private String published(Draft draft) {
    var created = blueprints.create(draft);
    return blueprints.publish(created.id(), new PublishRequest(created.draftSha256())).blueprintId();
  }

  private Draft writeDraft(Node... coders) {
    var nodes = new java.util.ArrayList<Node>(List.of(coders));
    var edges = new java.util.ArrayList<Edge>();
    nodes.add(reviewer("final-review"));
    for (var coder : coders)
      edges.add(new Edge(coder.key(), "final-review", new HandoffContract(List.of(), "复核"), false));
    return new Draft(
        "工作区写入蓝图", "集成测试", "WORKSPACE_WRITE_AUTHORIZED", 1, nodes, edges, List.of());
  }

  private String workspace() {
    return workspaces
        .createIdeaWorkspace(
            List.of("index.html", "app.js", "a.txt", "b.txt", "c.java"))
        .id();
  }

  private static LaunchRequest request(String workspaceId, String key) {
    return new LaunchRequest(workspaceId, "目标", "mock", null, key, List.of(), List.of());
  }

  @Test
  void identicalLiteralWritesAreRejectedWithZeroRuns() {
    String ws = workspace();
    String bp = published(writeDraft(coder("code-a", "a.txt"), coder("code-b", "a.txt")));
    int tasksBefore = runs.tasks().size();
    int dispatchesBefore = dispatchCount();
    var error =
        assertThrows(
            ResponseStatusException.class,
            () -> launches.launch(bp, 1, request(ws, "ws-literal")));
    assertEquals(422, error.getStatusCode().value());
    assertEquals(tasksBefore, runs.tasks().size(), "冲突必须 0 运行");
    assertEquals(dispatchesBefore, dispatchCount(), "冲突必须 0 派发");
  }

  @Test
  void differentGlobsResolvingToSameFileAreRejected() {
    String ws = workspace();
    String bp = published(writeDraft(coder("code-a", "*.txt"), coder("code-b", "a.tx?")));
    int tasksBefore = runs.tasks().size();
    int dispatchesBefore = dispatchCount();
    var error =
        assertThrows(
            ResponseStatusException.class,
            () -> launches.launch(bp, 1, request(ws, "ws-glob")));
    assertEquals(dispatchesBefore, dispatchCount(), "冲突必须 0 派发");
    assertEquals(422, error.getStatusCode().value());
    assertEquals(tasksBefore, runs.tasks().size());
  }

  @Test
  void writeGlobMatchingNothingIsRejected() {
    String ws = workspace();
    String bp = published(writeDraft(coder("code-a", "*.kt")));
    int dispatchesBefore = dispatchCount();
    var error =
        assertThrows(
            ResponseStatusException.class,
            () -> launches.launch(bp, 1, request(ws, "ws-empty")));
    assertEquals(422, error.getStatusCode().value());
    assertEquals(dispatchesBefore, dispatchCount(), "空匹配必须 0 派发");
  }

  @Test
  void disjointWritesAcceptedAndReadOnlyRunCanBeForked() throws Exception {
    String ws = workspace();
    String writeBlueprint =
        published(writeDraft(coder("code-a", "a.txt"), coder("code-b", "*.java")));
    var accepted = launches.launch(writeBlueprint, 1, request(ws, "ws-disjoint"));
    assertNotNull(accepted.runId(), "不相交写集必须放行");
    var plan = plans.workflowPlan(accepted.runId());
    assertEquals(1, plan.maxAttempts());

    // 只读运行用于分叉：不触发写审批与工作区覆盖守卫。
    var agent =
        components.publishAgent(
            components
                .createAgent(
                    new dev.workbench.privateagent.PrivateComponentModels.AgentRequest(
                        "只读分析 Agent", "读取授权文件", "分析授权文件",
                        "列出已读文件与待验证项", "ANALYST", true, "mock",
                        List.of(), List.of(), "FIXED", "v2",
                        List.of("WORKSPACE_READ"), List.of(),
                        new dev.workbench.privateagent.PrivateComponentModels.BudgetSpec(2, 2),
                        java.util.Map.of()))
                .id());
    var readNode =
        new Node(
            "inspect", "只读分析", "WORKER", "private", "pa-" + agent.id(), 1,
            List.of("a.txt"), List.of(), List.of(), new Budget(2, 2), null, false, 0, 0);
    String readBlueprint =
        published(
            new Draft(
                "只读蓝图", "集成测试", "WORKSPACE_READ_ONLY", 2,
                List.of(readNode), List.of(), List.of()));
    var readRun = launches.launch(readBlueprint, 1, request(ws, "ws-read"));
    awaitTerminal(readRun.runId());
    assertEquals("COMPLETED", runs.run(readRun.runId()).get("STATUS"));

    var forked =
        forks.fork(
            readRun.runId(),
            new dev.workbench.planning.RunForkService.Request(null, null, null, null, null));
    var child = plans.workflowPlan(forked.runId());
    assertEquals(plans.workflowPlan(readRun.runId()).scope(), child.scope());
    assertEquals(2, child.maxAttempts(), "分叉必须保留尝试上限");
    Integer parentOverrides =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM plan_nodes WHERE run_id = ? AND model_override_json IS NOT NULL",
            Integer.class,
            readRun.runId());
    Integer childOverrides =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM plan_nodes WHERE run_id = ? AND model_override_json IS NOT NULL",
            Integer.class,
            forked.runId());
    assertEquals(parentOverrides, childOverrides, "分叉必须保留节点模型覆盖");
    var inspect =
        plans.find(forked.runId()).stream()
            .filter(node -> "inspect".equals(node.key()))
            .findFirst()
            .orElseThrow();
    assertTrue((inspect.budget() == null || inspect.budget().maxModelCalls() == 2));
  }

  @Test
  void privateCoderWithOnlyPrivateWriteMaterializesAndNarrowsToPattern() {
    String ws = workspace();
    var tool =
        components.publishTool(
            components
                .createTool(
                    new dev.workbench.privateagent.PrivateComponentModels.ToolRequest(
                        "补丁写入", "受限写入", "WRITE", List.of(".txt"), "v2", "HIGH",
                        "{\"allowedPathPatterns\":[\"a.txt\"]}", null, null))
                .id());
    var readTool =
        components.publishTool(
            components
                .createTool(
                    new dev.workbench.privateagent.PrivateComponentModels.ToolRequest(
                        "补丁读取", "受限读取", "READ", List.of(".txt"), "v2", "LOW",
                        null, null, null))
                .id());
    int readVersion = toolConfig.toolVersions(readTool.id()).getFirst().currentVersion();
    int writeVersion = toolConfig.toolVersions(tool.id()).getFirst().currentVersion();
    var agent =
        components.publishAgent(
            components
                .createAgent(
                    new dev.workbench.privateagent.PrivateComponentModels.AgentRequest(
                        "补丁 Coder", "只写 a.txt", "按目标写入", "返回写入路径", "CODER", true,
                        "mock", List.of(),
                        List.of(
                            new dev.workbench.privateagent.PrivateComponentModels.ComponentRef(
                                readTool.id(), readVersion),
                            new dev.workbench.privateagent.PrivateComponentModels.ComponentRef(
                                tool.id(), writeVersion)),
                        "FIXED", "v2", List.of(), List.of(),
                        new dev.workbench.privateagent.PrivateComponentModels.BudgetSpec(2, 2),
                        java.util.Map.of()))
                .id());
    String blueprint =
        published(
            writeDraft(
                new Node(
                    "code", "实现", "WORKER", "private", "pa-" + agent.id(), 1,
                    List.of("*.txt"), List.of("*.txt"), List.of(), new Budget(2, 2),
                    null, false, 0, 0)));
    var run = launches.launch(blueprint, 1, request(ws, "ws-private-write"));
    assertNotNull(run.runId());
    String sourceKind =
        jdbc.queryForObject(
            "SELECT agent_kind FROM plan_node_agent_bindings WHERE run_id = ? AND definition_id = ?",
            String.class,
            run.runId(),
            "pa-" + agent.id());
    assertEquals("PRIVATE", sourceKind, "私有 CODER 必须物化为 PRIVATE 绑定");
    var version =
        privateAgents.version(
            new dev.workbench.framework.agent.definition.AgentDefinitionRef(
                "pa-" + agent.id(), 1));
    var resolution =
        privateAgents.grants(
            version, dev.workbench.domain.AgentRole.CODER,
            List.of("a.txt", "b.txt"), List.of("a.txt", "b.txt"));
    assertEquals(2, resolution.granted().size(), "读、写两个私有文件工具都应解析");
    var writeGrant =
        resolution.granted().stream()
            .filter(grant -> grant.kind() == dev.workbench.domain.ToolKind.WORKSPACE_WRITE)
            .findFirst()
            .orElseThrow();
    assertEquals(
        List.of("a.txt"),
        writeGrant.allowedPaths(),
        "写授权必须被路径模式收窄到 a.txt");
    assertTrue(
        privateAgents.builtinTools(version).isEmpty(), "内置工具为空时也允许仅私有一等公民");
  }

  private int dispatchCount() {
    return (int)
        org.springframework.test.util.ReflectionTestUtils.getField(
            runService, "dispatchInvocationCount");
  }

  private void awaitStatus(String runId, String expected) throws InterruptedException {
    for (int attempt = 0; attempt < 200; attempt++) {
      if (expected.equals(runs.run(runId).get("STATUS"))) return;
      Thread.sleep(100);
    }
    throw new AssertionError("期望 " + expected + "，实际 " + runs.run(runId).get("STATUS"));
  }

  @Test
  void workspaceBreakpointPausesResumesThenForkPreservesV2Fields() throws Exception {
    String ws = workspace();
    var agent =
        components.publishAgent(
            components
                .createAgent(
                    new dev.workbench.privateagent.PrivateComponentModels.AgentRequest(
                        "断点只读 Agent", "读取授权文件", "分析授权文件",
                        "列出已读文件与待验证项", "ANALYST", true, "mock",
                        List.of(), List.of(), "FIXED", "v2",
                        List.of("WORKSPACE_READ"), List.of(),
                        new dev.workbench.privateagent.PrivateComponentModels.BudgetSpec(3, 2),
                        java.util.Map.of()))
                .id());
    var inspect =
        new Node(
            "inspect", "只读分析", "WORKER", "private", "pa-" + agent.id(), 1,
            List.of("a.txt"), List.of(), List.of(), new Budget(3, 2), null, true, 0, 0);
    var review = reviewer("final-review");
    String blueprint =
        published(
            new Draft(
                "断点只读蓝图", "集成测试", "WORKSPACE_READ_ONLY", 2,
                List.of(inspect, review),
                List.of(
                    new Edge(
                        "inspect", "final-review",
                        new HandoffContract(List.of("a.txt"), "复核"), false)),
                List.of()));
    var launched = launches.launch(blueprint, 1, request(ws, "ws-breakpoint-read"));
    awaitStatus(launched.runId(), "PAUSED");
    String breakpoints =
        jdbc.queryForObject(
            "SELECT breakpoints_json FROM workflow_plan_controls WHERE run_id = ?",
            String.class,
            launched.runId());
    var inspectNode =
        plans.find(launched.runId()).stream()
            .filter(node -> "inspect".equals(node.key()))
            .findFirst()
            .orElseThrow();
    assertTrue(
        breakpoints.contains(inspectNode.id().toString()),
        "断点必须在目标节点 UUID 上生效：" + breakpoints);
    runService.resume(launched.runId());
    awaitStatus(launched.runId(), "COMPLETED");

    var forked =
        forks.fork(
            launched.runId(),
            new dev.workbench.planning.RunForkService.Request(null, null, null, null, null));
    assertEquals(
        plans.workflowPlan(launched.runId()).scope(), plans.workflowPlan(forked.runId()).scope());
    assertEquals(2, plans.workflowPlan(forked.runId()).maxAttempts());
    assertEquals(
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM plan_edge_contracts WHERE run_id = ?", Integer.class, launched.runId()),
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM plan_edge_contracts WHERE run_id = ?", Integer.class, forked.runId()),
        "分叉必须保留边契约");
    assertEquals(
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM plan_nodes WHERE run_id = ? AND model_override_json IS NOT NULL",
            Integer.class,
            launched.runId()),
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM plan_nodes WHERE run_id = ? AND model_override_json IS NOT NULL",
            Integer.class,
            forked.runId()),
        "分叉必须保留模型覆盖");
    var parentSource =
        jdbc.queryForMap(
            "SELECT source_blueprint_id, source_blueprint_version, source_blueprint_sha256"
                + " FROM workflow_plans WHERE run_id = ?",
            launched.runId());
    var childSource =
        jdbc.queryForMap(
            "SELECT source_blueprint_id, source_blueprint_version, source_blueprint_sha256"
                + " FROM workflow_plans WHERE run_id = ?",
            forked.runId());
    assertEquals(parentSource, childSource, "分叉必须保留来源蓝图引用");
  }

  private void awaitTerminal(String runId) throws InterruptedException {
    for (int attempt = 0; attempt < 200; attempt++) {
      String status = String.valueOf(runs.run(runId).get("STATUS"));
      if (!status.equals("PENDING") && !status.equals("QUEUED") && !status.equals("RUNNING"))
        return;
      Thread.sleep(100);
    }
  }
}
