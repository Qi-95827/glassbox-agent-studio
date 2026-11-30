package dev.workbench.delivery;

import dev.workbench.store.HandoffAttributionStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * 交接边的三列透视投影。
 *
 * <p>接收方分两类，权威表不同：
 *
 * <ul>
 *   <li>{@code AGENT}：{@code workflow_handoffs} 回执 + 归因行；缺归因行时降级为 {@code LEGACY_ESTIMATE_ONLY}；
 *   <li>{@code SYSTEM_CHECK}：{@code workflow_check_inputs} 冻结输入 + {@code workflow_checks} 结论；模型归因一律
 *       {@code NOT_APPLICABLE}，绝不伪造尝试或归因行。
 * </ul>
 *
 * <p>已知边界：首调注入状态（{@code INJECTED_FULL} 等）需要模型适配层回调，本迭代尚未接线；因此 Agent 接收只会出现
 * {@code ACCEPTED_NO_MODEL_CALL} 或历史降级。载荷可用性由 {@code model_call_payload_purges} 与载荷行共同判定。
 */
@Component
public class HandoffEdgeProjector {
  private final JdbcTemplate jdbc;
  private final HandoffAttributionStore attributions;
  private final dev.workbench.store.RunRecordReadPort runs;
  private final dev.workbench.ownership.OwnershipService ownership;
  private final ExecutionNodeDetailProjector details;

  public HandoffEdgeProjector(
      JdbcTemplate jdbc,
      HandoffAttributionStore attributions,
      dev.workbench.store.RunRecordReadPort runs,
      dev.workbench.ownership.OwnershipService ownership,
      ExecutionNodeDetailProjector details) {
    this.jdbc = jdbc;
    this.attributions = attributions;
    this.runs = runs;
    this.ownership = ownership;
    this.details = details;
  }

  /** 一次出现；{@code sourceKind} 为 {@code AGENT} 或 {@code SYSTEM_CHECK}。 */
  public record Occurrence(
      String receiverKind,
      String receiverId,
      Integer receiverAttemptNo,
      String sourceKind,
      String sourceRunId,
      String acceptedAt) {}

  /** 单轮详情。 */
  public record Detail(
      Occurrence occurrence,
      Column upstream,
      Column platform,
      Column receiver,
      List<String> notes) {}

  public record Column(Map<String, Object> values, List<String> notes) {}

  /** 取该边的全部出现，按 {@code acceptedAt} 降序、同时间按接收标识稳定排序。 */
  public List<Occurrence> occurrences(String runId, String fromNodeId, String toNodeId) {
    requireEdge(runId, fromNodeId, toNodeId);
    var result = new ArrayList<Occurrence>();
    result.addAll(agentOccurrences(runId, fromNodeId, toNodeId));
    result.addAll(checkOccurrences(runId, fromNodeId, toNodeId));
    result.sort(
        (left, right) -> {
          int byTime = right.acceptedAt().compareTo(left.acceptedAt());
          return byTime != 0 ? byTime : left.receiverId().compareTo(right.receiverId());
        });
    return List.copyOf(result);
  }

  /**
   * 选中一轮并投影三列。
   *
   * @param receiverKind {@code AGENT} 或 {@code SYSTEM_CHECK}
   * @param receiverId Agent 接收为尝试 ID；系统检查接收为 {@code workflow_checks.id}
   */
  public Detail detail(
      String runId,
      String fromNodeId,
      String toNodeId,
      String receiverKind,
      String receiverId) {
    var occurrences = occurrences(runId, fromNodeId, toNodeId);
    var selected =
        occurrences.stream()
            .filter(item -> item.receiverKind().equalsIgnoreCase(receiverKind))
            .filter(item -> item.receiverId().equals(receiverId))
            .findFirst()
            .orElseThrow(
                () ->
                    new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "指定接收记录不属于当前运行与边。"));
    return "SYSTEM_CHECK".equalsIgnoreCase(receiverKind) || selected.receiverKind().equals("SYSTEM_CHECK")
        ? checkDetail(runId, fromNodeId, toNodeId, selected)
        : agentDetail(runId, fromNodeId, toNodeId, selected);
  }

  private List<Occurrence> agentOccurrences(String runId, String from, String to) {
    var result = new ArrayList<Occurrence>();
    result.addAll(
        jdbc.query(
            "SELECT h.receiver_attempt_id AS receiver, a.attempt_no AS attempt_no,"
                + " h.accepted_at AS accepted_at,"
                + " (SELECT sp.run_id FROM workflow_attempts s"
                + "   JOIN plan_nodes sn ON sn.id = s.node_id"
                + "   JOIN workflow_plans sp ON sp.id = sn.plan_version_id"
                + "   WHERE s.id = h.sender_attempt_id) AS source_run_id"
                + " FROM workflow_handoffs h"
                + " JOIN workflow_attempts a ON a.id = h.receiver_attempt_id"
                + " JOIN plan_nodes n ON n.id = a.node_id"
                + " JOIN workflow_plans p ON p.id = n.plan_version_id"
                + " WHERE p.run_id = ? AND h.dependency_node_id = ? AND a.node_id = ?",
            (resultSet, index) ->
                new Occurrence(
                    "AGENT",
                    resultSet.getString("receiver"),
                    resultSet.getInt("attempt_no"),
                    "AGENT",
                    sourceRun(resultSet.getString("source_run_id"), runId),
                    resultSet.getString("accepted_at")),
            runId,
            from,
            to));
    // 系统检查产出交给下游 Agent 时使用独立收据表：必须同样计入 Agent 接收轮次，否则来源被误标成 Agent。
    result.addAll(
        jdbc.query(
            "SELECT hc.receiver_attempt_id AS receiver, a.attempt_no AS attempt_no,"
                + " hc.accepted_at AS accepted_at,"
                + " (SELECT i.source_run_id FROM workflow_check_inputs i"
                + "   JOIN workflow_checks c ON c.id = i.check_id"
                + "   WHERE c.id = hc.check_id AND i.dependency_node_id = hc.dependency_node_id"
                + "   LIMIT 1) AS source_run_id"
                + " FROM workflow_handoff_checks hc"
                + " JOIN workflow_attempts a ON a.id = hc.receiver_attempt_id"
                + " JOIN plan_nodes n ON n.id = a.node_id"
                + " JOIN workflow_plans p ON p.id = n.plan_version_id"
                + " WHERE p.run_id = ? AND hc.dependency_node_id = ? AND a.node_id = ?",
            (resultSet, index) ->
                new Occurrence(
                    "AGENT",
                    resultSet.getString("receiver"),
                    resultSet.getInt("attempt_no"),
                    "SYSTEM_CHECK",
                    sourceRun(resultSet.getString("source_run_id"), runId),
                    resultSet.getString("accepted_at")),
            runId,
            from,
            to));
    return List.copyOf(result);
  }

  private List<Occurrence> checkOccurrences(String runId, String from, String to) {
    return jdbc.query(
        "SELECT i.check_id AS receiver, c.attempt_no AS attempt_no, c.started_at AS started_at,"
            + " i.source_run_id AS source_run_id"
            + " FROM workflow_check_inputs i"
            + " JOIN workflow_checks c ON c.id = i.check_id"
            + " JOIN plan_nodes n ON n.id = c.node_id"
            + " JOIN workflow_plans p ON p.id = n.plan_version_id"
            + " WHERE p.run_id = ? AND i.dependency_node_id = ? AND c.node_id = ?",
        (resultSet, index) ->
            new Occurrence(
                "SYSTEM_CHECK",
                resultSet.getString("receiver"),
                resultSet.getInt("attempt_no"),
                "SYSTEM_CHECK",
                sourceRun(resultSet.getString("source_run_id"), runId),
                resultSet.getString("started_at")),
        runId,
        from,
        to);
  }

  /** 跨运行复用（父运行节点）时返回真实来源运行；缺失或历史数据回退当前运行。 */
  private static String sourceRun(String sourceRunId, String fallback) {
    return sourceRunId == null || sourceRunId.isBlank() ? fallback : sourceRunId;
  }

  private Detail agentDetail(String runId, String from, String to, Occurrence occurrence) {
    var upstream = new LinkedHashMap<String, Object>();
    upstream.put("sourceRunId", occurrence.sourceRunId());
    upstream.put("senderAttemptId", senderAttempt(occurrence.receiverId(), from));
    var upstreamNotes = new ArrayList<String>();
    var toolEvidence =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM workflow_handoff_tool_evidence"
                + " WHERE receiver_attempt_id = ? AND dependency_node_id = ?",
            Integer.class,
            occurrence.receiverId(),
            from);
    if (toolEvidence == null || toolEvidence == 0)
      upstreamNotes.add("该次交接未附带工具证据");
    upstream.put("toolEvidenceCount", toolEvidence == null ? 0 : toolEvidence);

    var attribution = attributions.attribution(occurrence.receiverId(), from).orElse(null);
    var receiver = new LinkedHashMap<String, Object>();
    var receiverNotes = new ArrayList<String>();
    String legacy = "LEGACY_ESTIMATE_ONLY";
    if (attribution == null) {
      receiver.put("attribution", legacy);
      receiver.put("modelCallId", null);
      receiver.put("injectedChars", 0);
      receiver.put("estimatedTokens", null);
      receiver.put("excerptPreview", null);
      receiverNotes.add("历史运行缺少上下文归因行，只能查看整次 HANDOFF 估算");
    } else {
      receiver.put("attribution", attribution.status());
      receiver.put("modelCallId", attribution.modelCallId());
      receiver.put("injectedChars", attribution.injectedChars());
      receiver.put("estimatedTokens", attribution.estimatedTokens());
      receiver.put("excerptPreview", attribution.excerptPreview());
    }
    String modelCallId = attribution == null ? null : attribution.modelCallId();
    boolean purged =
        modelCallId != null && attributions.purged(modelCallId);
    boolean hasPayload =
        modelCallId != null
            && Boolean.TRUE.equals(
                jdbc.queryForObject(
                    "SELECT COUNT(*) > 0 FROM model_call_payloads WHERE model_call_id = ?",
                    Boolean.class,
                    modelCallId));
    // 四态判定：缺归因行的历史运行不可判定载荷；已认领未首调才是 NOT_APPLICABLE；
    // 有载荷 → 可查看；无载荷但命中清理凭证 → 已清理；已绑定调用却无载荷也无凭证 → 不可用。
    String availability;
    if (attribution == null) availability = "UNAVAILABLE";
    else if (modelCallId == null) availability = "NOT_APPLICABLE";
    else if (hasPayload) availability = "AVAILABLE";
    else if (purged) availability = "PAYLOAD_PURGED";
    else availability = "UNAVAILABLE";
    receiver.put("payloadAvailability", availability);
    if (attribution == null)
      receiverNotes.add("历史运行缺少上下文归因行，无法判定载荷可用性。");
    else if ("UNAVAILABLE".equals(availability))
      receiverNotes.add("已绑定模型调用但载荷不可用，且没有清理凭证；请检查轨迹保留策略。");

    var platform = new LinkedHashMap<String, Object>();
    platform.put("handoffChecks", handoffChecks(occurrence.receiverId(), from));
    platform.put("edgeContract", edgeContract(runId, from, to));
    var senderFunnel = funnelOf(senderAttempt(occurrence.receiverId(), from));
    var receiverFunnel = funnelOf(occurrence.receiverId());
    platform.put("senderToolFunnel", senderFunnel);
    platform.put("receiverToolFunnel", receiverFunnel);
    var funnelDiff = diffToolFunnels(senderFunnel, receiverFunnel);
    platform.put("toolFunnelDiff", funnelDiff);
    var platformNotes = new ArrayList<String>();
    if (platform.get("edgeContract") == null) platformNotes.add("未声明边契约");
    if (senderFunnel == null || receiverFunnel == null) platformNotes.add("缺少一端装配快照，无法对照工具漏斗");
    else if (!funnelDiff.isEmpty()) platformNotes.add("发送/接收两端工具漏斗存在差异");

    return new Detail(
        occurrence,
        new Column(java.util.Collections.unmodifiableMap(upstream), List.copyOf(upstreamNotes)),
        new Column(java.util.Collections.unmodifiableMap(platform), List.copyOf(platformNotes)),
        new Column(java.util.Collections.unmodifiableMap(receiver), List.copyOf(receiverNotes)),
        List.of());
  }

  private Detail checkDetail(String runId, String from, String to, Occurrence occurrence) {
    var row =
        jdbc.query(
            "SELECT i.source_kind AS source_kind, i.source_attempt_id AS source_attempt_id,"
                + " i.source_check_id AS source_check_id, i.source_run_id AS source_run_id,"
                + " i.result_sha256 AS result_sha256,"
                + " c.status AS status, c.summary AS summary, c.attempt_no AS attempt_no"
                + " FROM workflow_check_inputs i JOIN workflow_checks c ON c.id = i.check_id"
                + " WHERE i.check_id = ? AND i.dependency_node_id = ?",
            (resultSet, index) -> {
              var values = new LinkedHashMap<String, Object>();
              values.put("sourceKind", resultSet.getString("source_kind"));
              values.put("sourceAttemptId", resultSet.getString("source_attempt_id"));
              values.put("sourceCheckId", resultSet.getString("source_check_id"));
              values.put("sourceRunId", resultSet.getString("source_run_id"));
              values.put("checkInputResultSha256", resultSet.getString("result_sha256"));
              return values;
            },
            occurrence.receiverId(),
            from);
    var upstreamValues =
        row.isEmpty() ? new LinkedHashMap<String, Object>() : new LinkedHashMap<>(row.getFirst());
    var platform =
        jdbc.query(
            "SELECT status, summary FROM workflow_checks WHERE id = ?",
            (resultSet, index) -> {
              var values = new LinkedHashMap<String, Object>();
              values.put("checkStatus", resultSet.getString("status"));
              values.put("checkSummary", resultSet.getString("summary"));
              return values;
            },
            occurrence.receiverId());
    var receiver = new LinkedHashMap<String, Object>();
    receiver.put("modelAttribution", "NOT_APPLICABLE");
    receiver.put("toolFunnel", "NOT_APPLICABLE");
    receiver.put("tokens", "NOT_APPLICABLE");
    receiver.put("payloadAvailability", "NOT_APPLICABLE");
    if (!platform.isEmpty()) receiver.putAll(platform.getFirst());
    var platformColumn = new LinkedHashMap<String, Object>();
    platformColumn.put("edgeContract", edgeContract(runId, from, to));
    return new Detail(
        occurrence,
        new Column(
            java.util.Collections.unmodifiableMap(upstreamValues),
            upstreamValues.isEmpty() ? List.of("缺少冻结的检查输入") : List.of()),
        new Column(
            java.util.Collections.unmodifiableMap(platformColumn), List.of("系统检查接收没有平台闸门差异")),
        new Column(
            java.util.Collections.unmodifiableMap(receiver),
            List.of("系统检查接收不产生 Agent 尝试、模型调用或上下文归因行")),
        List.of("系统检查接收的模型与工具归因显示为「不适用」"));
  }

  /**
   * 双端工具漏斗差异：按发送尝试与接收尝试各自的 Agent 授予表逐工具对照。
   *
   * <p>只返回真正变化的工具（新增/移除/版本变化），相同授予不灌水；两端都无记录时返回空。
   */
  private ExecutionViewService.ToolFunnelView funnelOf(String attemptId) {
    if (details == null || attemptId == null || attemptId.isBlank()) return null;
    var location =
        jdbc.query(
            "SELECT a.node_id AS node_id, p.run_id AS run_id FROM workflow_attempts a"
                + " JOIN plan_nodes n ON n.id = a.node_id"
                + " JOIN workflow_plans p ON p.id = n.plan_version_id WHERE a.id = ?",
            (resultSet, index) ->
                new String[] {resultSet.getString("run_id"), resultSet.getString("node_id")},
            attemptId);
    if (location.isEmpty()) return null;
    try {
      return details.attemptToolFunnel(location.getFirst()[0], location.getFirst()[1], attemptId);
    } catch (RuntimeException unavailable) {
      // 跨运行父节点可能不在当前归属校验范围；返回空让平台列显式提示「无装配证据」。
      return null;
    }
  }

  /** 纯函数：按指定尝试的双端漏斗对照，只列新增/移除/版本或过滤原因变化。 */
  static java.util.List<java.util.Map<String, Object>> diffToolFunnels(
      ExecutionViewService.ToolFunnelView sender, ExecutionViewService.ToolFunnelView receiver) {
    var leftGranted = granted(sender);
    var rightGranted = granted(receiver);
    var leftFiltered = filtered(sender);
    var rightFiltered = filtered(receiver);
    var kinds = new java.util.TreeSet<String>();
    kinds.addAll(leftGranted.keySet());
    kinds.addAll(rightGranted.keySet());
    kinds.addAll(leftFiltered.keySet());
    kinds.addAll(rightFiltered.keySet());
    var diff = new java.util.ArrayList<java.util.Map<String, Object>>();
    for (String kind : kinds) {
      Object sent = leftGranted.get(kind);
      Object received = rightGranted.get(kind);
      String sentReason = leftFiltered.get(kind);
      String receivedReason = rightFiltered.get(kind);
      if (java.util.Objects.equals(sent, received)
          && java.util.Objects.equals(sentReason, receivedReason)) continue;
      String state;
      if (sent == null && received == null) state = "FILTER_REASON_CHANGED";
      else if (sent == null) state = receivedReason == null ? "ADDED_ON_RECEIVER" : "FILTERED_ON_RECEIVER";
      else if (received == null) state = sentReason == null ? "REMOVED_ON_RECEIVER" : "FILTERED_ON_SENDER";
      else state = "VERSION_CHANGED";
      var row = new LinkedHashMap<String, Object>();
      row.put("tool", kind);
      row.put("senderVersion", sent);
      row.put("receiverVersion", received);
      row.put("senderFilteredReason", sentReason);
      row.put("receiverFilteredReason", receivedReason);
      row.put("state", state);
      diff.add(java.util.Collections.unmodifiableMap(row));
    }
    return java.util.List.copyOf(diff);
  }

  private static java.util.Map<String, Object> granted(
      ExecutionViewService.ToolFunnelView funnel) {
    var values = new java.util.TreeMap<String, Object>();
    if (funnel != null) {
      for (var grant : funnel.granted()) values.put(grant.kind(), grant.version());
    }
    return values;
  }

  private static java.util.Map<String, String> filtered(
      ExecutionViewService.ToolFunnelView funnel) {
    var values = new java.util.TreeMap<String, String>();
    if (funnel != null) {
      for (var filter : funnel.filtered()) values.put(filter.kind(), filter.reason());
    }
    return values;
  }

  /** 同一接收尝试可能有多条上游，必须按 {@code (receiver_attempt_id, dependency_node_id)} 联合定位。 */
  private String senderAttempt(String receiverAttemptId, String dependencyNodeId) {
    var rows =
        jdbc.queryForList(
            "SELECT sender_attempt_id FROM workflow_handoffs"
                + " WHERE receiver_attempt_id = ? AND dependency_node_id = ?",
            String.class,
            receiverAttemptId,
            dependencyNodeId);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private List<Map<String, Object>> handoffChecks(String receiverAttemptId, String dependency) {
    return jdbc.query(
        "SELECT check_id, accepted_at FROM workflow_handoff_checks"
            + " WHERE receiver_attempt_id = ? AND dependency_node_id = ?",
        (resultSet, index) -> {
          var values = new LinkedHashMap<String, Object>();
          values.put("checkId", resultSet.getString("check_id"));
          values.put("acceptedAt", resultSet.getString("accepted_at"));
          return values;
        },
        receiverAttemptId,
        dependency);
  }

  private Map<String, Object> edgeContract(String runId, String from, String to) {
    var rows =
        jdbc.queryForList(
            "SELECT contract_json, contract_sha256 FROM plan_edge_contracts"
                + " WHERE run_id = ? AND from_node_id = ? AND to_node_id = ?",
            runId,
            from,
            to);
    if (rows.isEmpty()) return null;
    var values = new LinkedHashMap<String, Object>();
    values.put("contractJson", rows.getFirst().get("contract_json"));
    values.put("contractSha256", rows.getFirst().get("contract_sha256"));
    return java.util.Collections.unmodifiableMap(values);
  }

  /**
   * 运行归属与有向依赖校验。
   *
   * <p>先确认当前会话可读该运行（不可读与不存在统一返回 404，避免泄露存在性），
   * 再确认 {@code fromNodeId → toNodeId} 在该运行计划中确实是一条有向依赖边；只数两个节点存在不算通过。
   */
  private void requireEdge(String runId, String fromNodeId, String toNodeId) {
    requireRunOwnership(runId);
    Integer edge =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM plan_node_dependencies"
                + " WHERE run_id = ? AND prerequisite_id = ? AND node_id = ?",
            Integer.class,
            runId,
            fromNodeId,
            toNodeId);
    if (edge == null || edge < 1)
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "交接边不属于当前运行。");
  }

  private void requireRunOwnership(String runId) {
    String taskId;
    try {
      taskId = runs.runSnapshot(runId).taskId().toString();
    } catch (org.springframework.dao.EmptyResultDataAccessException missing) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "运行不存在。");
    }
    if (taskId == null || !ownership.canReadTask(taskId))
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "运行不存在。");
  }

  static String normalizeKind(String receiverKind) {
    String value = receiverKind == null ? "" : receiverKind.strip().toUpperCase(Locale.ROOT);
    if (!value.equals("AGENT") && !value.equals("SYSTEM_CHECK"))
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "receiverKind 只能是 AGENT 或 SYSTEM_CHECK。");
    return value;
  }
}
