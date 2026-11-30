package dev.workbench.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 真实两节点运行后的首调归因断言。
 *
 * <p>使用 {@code TEXT_ONLY} 蓝图与模拟模型：analyze 的产出交给 review，review 的首个模型调用后
 * 归因行必须从「已认领未调模型」推进到实际注入状态，并绑定模型调用标识。节点工具预算必须大于 0，
 * 否则运行会按设计停在 {@code LIMITED}（工具调用次数达到上限），不会进入模型调用。
 */
@SpringBootTest(
    classes = WorkbenchApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:handoff_first_call_flow;DB_CLOSE_DELAY=-1",
      "workbench.workspace-root=${java.io.tmpdir}/agent-workbench-first-call"
    })
class HandoffFirstCallAttributionIntegrationTest {
  @Autowired private BlueprintService blueprints;
  @Autowired private BlueprintLaunchService launches;
  @Autowired private RunRecordService runs;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private dev.workbench.planning.PlanService plans;
  @Autowired private dev.workbench.delivery.HandoffEdgeProjector handoffs;
  @Autowired private dev.workbench.maintenance.DataRetentionService retention;

  private static Node node(String key, String role, String kind) {
    return node(key, role, kind, null);
  }

  private static Node node(
      String key, String role, String kind, BlueprintModels.ModelOverride override) {
    return new Node(
        key,
        "节点 " + key,
        role,
        kind,
        "builtin-" + kind,
        null,
        List.of(),
        List.of(),
        List.of(),
        new Budget(2, 2),
        override,
        false,
        0,
        0);
  }

  private String launchTwoNodeBlueprint() {
    return launchTwoNodeBlueprint("mock", null);
  }

  private String launchTwoNodeBlueprint(
      String taskModelMode, BlueprintModels.ModelOverride override) {
    var created =
        blueprints.create(
            new Draft(
                "首调归因闭环",
                "集成测试",
                "TEXT_ONLY",
                2,
                List.of(
                    node("analyze", "WORKER", "analyst", override),
                    node("review", "REVIEWER", "reviewer", override)),
                List.of(new Edge("analyze", "review", new HandoffContract(List.of(), "复核"), false)),
                List.of()));
    var version = blueprints.publish(created.id(), new PublishRequest(created.draftSha256()));
    return launches
        .launch(
            version.blueprintId(),
            version.version(),
            new LaunchRequest(null, "检查首调归因", taskModelMode, null, null, List.of(), List.of()))
        .runId();
  }

  private String awaitTerminal(String runId) throws InterruptedException {
    for (int attempt = 0; attempt < 150; attempt++) {
      var status = String.valueOf(runs.run(runId).get("STATUS"));
      if (!status.equals("RUNNING") && !status.equals("PENDING") && !status.equals("QUEUED"))
        return status;
      Thread.sleep(200);
    }
    return String.valueOf(runs.run(runId).get("STATUS"));
  }

  @Test
  void nodeModelOverrideWinsOverTaskLevelModelWithoutProviderKey() throws InterruptedException {
    // 任务级是 deepseek（本机没有可用密钥），两个节点都覆盖为 mock：只有覆盖真正生效时运行才能完成。
    String runId =
        launchTwoNodeBlueprint(
            "deepseek", new BlueprintModels.ModelOverride("mock", null));
    assertEquals(
        "COMPLETED",
        awaitTerminal(runId),
        "节点覆盖为 mock 时应完全绕过任务级 deepseek：" + runs.run(runId));
  }

  @Test
  void firstModelCallAdvancesAttributionFromClaimed() throws InterruptedException {
    String runId = launchTwoNodeBlueprint();
    String status = awaitTerminal(runId);
    assertEquals("COMPLETED", status, "两节点纯文本蓝图应以模拟模型完成：" + runs.run(runId));

    var rows =
        jdbc.queryForList(
            "SELECT attribution_status, model_call_id, raw_chars, injected_chars,"
                + " estimated_tokens, excerpt_preview"
                + " FROM workflow_handoff_context_attributions WHERE run_id = ?",
            runId);
    assertEquals(1, rows.size(), "review 必须对 analyze 恰好有一条归因");
    Map<String, Object> row = rows.getFirst();
    String attribution = String.valueOf(row.get("ATTRIBUTION_STATUS"));
    assertTrue(
        attribution.equals("INJECTED_FULL") || attribution.equals("DROPPED_BY_COMPACTION"),
        "首调后状态必须离开「已认领未调模型」，实际：" + attribution);
    assertNotNull(row.get("MODEL_CALL_ID"), "首调必须绑定模型调用标识");
    assertTrue(((Number) row.get("RAW_CHARS")).intValue() > 0, "原始字符数应大于 0");
    assertNotNull(row.get("EXCERPT_PREVIEW"), "认领期必须记录上游摘录");
    if (attribution.equals("INJECTED_FULL"))
      assertTrue(((Number) row.get("INJECTED_CHARS")).intValue() > 0, "完整注入应累加注入字符");
    else assertEquals(0, ((Number) row.get("INJECTED_CHARS")).intValue(), "被压缩丢弃时注入字符为 0");
    assertNotNull(row.get("ESTIMATED_TOKENS"), "首调后必须写入估算 token");
    assertTrue(((Number) row.get("ESTIMATED_TOKENS")).intValue() >= 0);

    // 清理凭证闭环：把已绑定的载荷改成过期，跑一次保留策略，透视必须显示「载荷已清理」且留下逐调用凭证。
    String modelCallId = String.valueOf(row.get("MODEL_CALL_ID"));
    jdbc.update(
        "UPDATE model_call_payloads SET created_at = ? WHERE model_call_id = ?",
        java.time.Instant.now().minus(java.time.Duration.ofDays(90)).toString(),
        modelCallId);
    var report = retention.purgeExpired();
    assertTrue(report.deletedPayloads() >= 1, "过期载荷应被清理");
    assertEquals(
        1,
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM model_call_payload_purges WHERE model_call_id = ?",
            Integer.class,
            modelCallId),
        "逐调用清理凭证必须写入");
    var analyze =
        plans.find(runId).stream()
            .filter(node -> "analyze".equals(node.key()))
            .findFirst()
            .orElseThrow();
    var review =
        plans.find(runId).stream()
            .filter(node -> "review".equals(node.key()))
            .findFirst()
            .orElseThrow();
    var edge = handoffs.occurrences(runId, analyze.id().toString(), review.id().toString());
    assertEquals(1, edge.size());
    var detail =
        handoffs.detail(
            runId,
            analyze.id().toString(),
            review.id().toString(),
            "AGENT",
            edge.getFirst().receiverId());
    assertEquals(
        "PAYLOAD_PURGED",
        detail.receiver().values().get("payloadAvailability"),
        "载荷清理后透视必须降级为已清理，而不是显示可查看");
  }

  @Test
  void boundCallWithoutPayloadAndWithoutPurgeReceiptIsUnavailable() throws Exception {
    String runId = launchTwoNodeBlueprint();
    assertEquals("COMPLETED", awaitTerminal(runId));
    var row =
        jdbc.queryForList(
            "SELECT model_call_id FROM workflow_handoff_context_attributions WHERE run_id = ?",
            runId)
            .getFirst();
    String modelCallId = String.valueOf(row.get("MODEL_CALL_ID"));
    assertNotNull(modelCallId, "首调必须已绑定模型调用");
    jdbc.update("DELETE FROM model_call_payloads WHERE model_call_id = ?", modelCallId);

    var nodes = plans.find(runId);
    var analyze = nodes.stream().filter(node -> "analyze".equals(node.key())).findFirst().orElseThrow();
    var review = nodes.stream().filter(node -> "review".equals(node.key())).findFirst().orElseThrow();
    var edge = handoffs.occurrences(runId, analyze.id().toString(), review.id().toString());
    var detail =
        handoffs.detail(
            runId,
            analyze.id().toString(),
            review.id().toString(),
            "AGENT",
            edge.getFirst().receiverId());
    assertEquals(
        "UNAVAILABLE",
        detail.receiver().values().get("payloadAvailability"),
        "已绑定调用但既无载荷也无清理凭证时必须判为不可用，不能误判 AVAILABLE");
  }

  @Test
  void claimedButNotYetCalledIsNotApplicableNotUnavailable() throws Exception {
    String runId = launchTwoNodeBlueprint();
    assertEquals("COMPLETED", awaitTerminal(runId));
    jdbc.update(
        "UPDATE workflow_handoff_context_attributions SET model_call_id = NULL,"
            + " attribution_status = 'ACCEPTED_NO_MODEL_CALL', injected_chars = 0,"
            + " estimated_tokens = 0, excerpt_preview = NULL WHERE run_id = ?",
        runId);
    var nodes = plans.find(runId);
    var analyze =
        nodes.stream().filter(node -> "analyze".equals(node.key())).findFirst().orElseThrow();
    var review =
        nodes.stream().filter(node -> "review".equals(node.key())).findFirst().orElseThrow();
    var edge = handoffs.occurrences(runId, analyze.id().toString(), review.id().toString());
    var detail =
        handoffs.detail(
            runId,
            analyze.id().toString(),
            review.id().toString(),
            "AGENT",
            edge.getFirst().receiverId());
    assertEquals(
        "NOT_APPLICABLE",
        detail.receiver().values().get("payloadAvailability"),
        "已认领但尚未首调时必须为 NOT_APPLICABLE，不能误报不可用");
  }

}
