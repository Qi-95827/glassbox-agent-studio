package dev.workbench.store;

import dev.workbench.domain.WorkbenchTime;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 交接上下文归因与载荷清理凭证。
 *
 * <p>归因行在接收尝试认领的同一事务内预插：此时还没有模型调用，因此状态固定为
 * {@code ACCEPTED_NO_MODEL_CALL}，注入字符为 0。首调绑定（{@code INJECTED_FULL} 等）需要模型适配层回调，
 * 本迭代尚未接线——这一点必须在报告与接口文案中如实标注，不能把「已认领」伪装成「已注入」。
 */
@Component
public class HandoffAttributionStore {
  private final JdbcTemplate jdbc;

  public HandoffAttributionStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** 接收尝试认领时预插；重复调用不覆盖已有行（后续调用不得覆盖首调）。 */
  public void accept(String receiverAttemptId, String dependencyNodeId, String runId, int rawChars) {
    accept(receiverAttemptId, dependencyNodeId, runId, rawChars, null);
  }

  /**
   * 预插归因并记录上游正文摘录（最多 200 字符）。
   *
   * <p>摘录只用于首调命中判定：最终提示词包含摘录即视为完整注入，否则视为被压缩丢弃；
   * 小比例改写无法从摘录可靠区分，因此不会伪造 {@code INJECTED_COMPACTED}。
   */
  public void accept(
      String receiverAttemptId,
      String dependencyNodeId,
      String runId,
      int rawChars,
      String upstreamText) {
    Integer existing =
        jdbc.queryForObject(
            "select count(*) from workflow_handoff_context_attributions"
                + " where receiver_attempt_id = ? and dependency_node_id = ?",
            Integer.class,
            receiverAttemptId,
            dependencyNodeId);
    if (existing != null && existing > 0) return;
    String now = WorkbenchTime.now();
    jdbc.update(
        "insert into workflow_handoff_context_attributions(receiver_attempt_id,"
            + " dependency_node_id, run_id, model_call_id, attribution_status, raw_chars,"
            + " injected_chars, estimated_tokens, excerpt_preview, created_at, updated_at)"
            + " values (?,?,?,null,'ACCEPTED_NO_MODEL_CALL',?,0,null,?,?,?)",
        receiverAttemptId,
        dependencyNodeId,
        runId,
        Math.max(0, rawChars),
        excerpt(upstreamText),
        now,
        now);
  }

  /**
   * 摘录上限固定 200 字符；**先对完整文本脱敏再截取**，避免密钥/令牌落在归因表或透视接口里。
   *
   * <p>JSON 走 {@code JsonLeafMasker} 的叶子脱敏与截断（失败自动回退文本脱敏），非 JSON 走
   * {@code SensitiveDataMasker} 的凭据规则；两者都只会返回掩码后的文本。
   */
  static String excerpt(String upstreamText) {
    if (upstreamText == null || upstreamText.isBlank()) return null;
    var masked =
        dev.workbench.framework.trace.JsonLeafMasker.maskAndTruncate(
            MASK_JSON, upstreamText, 200);
    String text = masked.text();
    if (text == null || text.isBlank()) return null;
    String stripped = text.strip();
    return stripped.length() <= 200 ? stripped : stripped.substring(0, 200);
  }

  private static final com.fasterxml.jackson.databind.ObjectMapper MASK_JSON =
      new com.fasterxml.jackson.databind.ObjectMapper();

  /**
   * 首调判定结果：状态与本次实际注入的字符数（估算 token 由字符数换算）。
   *
   * <p>「完整注入」= 提示词包含完整摘录；「部分注入」= 只包含较短的可见前缀（按最长命中前缀近似保留量）；
   * 两者都不命中 = 被压缩丢弃。这是近似判定，不解析压缩器内部区间，因此不声称精确。
   */
  record FirstCallDecision(String status, int injectedChars) {
    Integer estimatedTokens() {
      return injectedChars <= 0 ? 0 : (int) Math.ceil(injectedChars / 4.0);
    }
  }

  private static final int[] COMPACTED_PREFIX_STEPS = {120, 80, 40, 20};

  static FirstCallDecision decideFirstCall(String excerpt, String promptText) {
    if (excerpt == null || excerpt.isBlank() || promptText == null || promptText.isBlank())
      return new FirstCallDecision("DROPPED_BY_COMPACTION", 0);
    if (promptText.contains(excerpt)) return new FirstCallDecision("INJECTED_FULL", excerpt.length());
    for (int step : COMPACTED_PREFIX_STEPS) {
      if (excerpt.length() <= step) continue;
      String prefix = excerpt.substring(0, step);
      if (promptText.contains(prefix)) return new FirstCallDecision("INJECTED_COMPACTED", step);
    }
    return new FirstCallDecision("DROPPED_BY_COMPACTION", 0);
  }

  /**
   * 逐边精确判定：优先用该边**完整正文**命中，而不是 200 字摘录。
   *
   * <p>同前缀双上游各查各的正文，互不串边；未整体命中时用最长可命中前缀逼近压缩保留量，
   * 其余边一律 0，绝不用别的边的字符数顶替。
   */
  static FirstCallDecision decideFirstCall(String fullText, String excerpt, String promptText) {
    if (promptText == null || promptText.isBlank())
      return new FirstCallDecision("DROPPED_BY_COMPACTION", 0);
    if (fullText == null || fullText.isBlank()) return decideFirstCall(excerpt, promptText);
    if (promptText.contains(fullText))
      return new FirstCallDecision("INJECTED_FULL", fullText.length());
    int low = 1;
    int high = fullText.length() - 1;
    int best = 0;
    while (low <= high) {
      int middle = (low + high) >>> 1;
      if (promptText.contains(fullText.substring(0, middle))) {
        best = middle;
        low = middle + 1;
      } else {
        high = middle - 1;
      }
    }
    return best > 0
        ? new FirstCallDecision("INJECTED_COMPACTED", best)
        : new FirstCallDecision("DROPPED_BY_COMPACTION", 0);
  }

  /** 兼容旧断言：只返回状态。 */
  static String decideFirstCallStatus(String excerpt, String promptText) {
    return decideFirstCall(excerpt, promptText).status();
  }

  /**
   * 首次模型调用后回写归因：把该 Agent 的尝试行从「已认领未调模型」推进到实际注入状态。
   *
   * <p>尝试通过 {@code agent_id} 反查（一个 Agent 实例只对应一次尝试），只更新仍为
   * {@code ACCEPTED_NO_MODEL_CALL} 的行，重复调用不会覆盖已绑定的首调。注入字符按判定结果写入，
   * 估算 token 以「4 字符约 1 token」的保守换算写入 {@code estimated_tokens}，仅用于展示量级。
   */
  public int bindFirstModelCall(String agentId, String modelCallId, String promptText) {
    return bindFirstModelCall(agentId, modelCallId, promptText, java.util.Map.of());
  }

  /**
   * 逐边绑定：{@code fullTexts} 为依赖节点 → 该边完整正文；缺失时回退摘录判定。
   *
   * <p>只推进仍为 {@code ACCEPTED_NO_MODEL_CALL} 的行，重复调用不覆盖首调。
   */
  public int bindFirstModelCall(
      String agentId,
      String modelCallId,
      String promptText,
      java.util.Map<String, String> fullTexts) {
    if (agentId == null || modelCallId == null) return 0;
    var attempts =
        jdbc.queryForList(
            "select id from workflow_attempts where agent_id = ?", String.class, agentId);
    if (attempts.isEmpty()) return 0;
    String attemptId = attempts.getFirst();
    int updated = 0;
    for (var row : attributionsById(attemptId)) {
      if (!"ACCEPTED_NO_MODEL_CALL".equals(row.status())) continue;
      String fullText =
          fullTexts == null ? null : fullTexts.get(row.dependencyNodeId());
      var decision = decideFirstCall(fullText, row.excerptPreview(), promptText);
      int injected = "INJECTED_FULL".equals(decision.status()) ? row.rawChars() : decision.injectedChars();
      updated +=
          jdbc.update(
              "update workflow_handoff_context_attributions set model_call_id = ?,"
                  + " attribution_status = ?, injected_chars = ?, estimated_tokens = ?, updated_at = ?"
                  + " where receiver_attempt_id = ? and dependency_node_id = ?"
                  + " and attribution_status = 'ACCEPTED_NO_MODEL_CALL'",
              modelCallId,
              decision.status(),
              injected,
              decision.estimatedTokens(),
              WorkbenchTime.now(),
              attemptId,
              row.dependencyNodeId());
    }
    return updated;
  }

  /** 一条归因行；{@code modelCallId} 为空表示尚未绑定模型调用。 */
  public record AttributionRow(
      String receiverAttemptId,
      String dependencyNodeId,
      String runId,
      String modelCallId,
      String status,
      int rawChars,
      int injectedChars,
      Integer estimatedTokens,
      String excerptPreview,
      String createdAt,
      String updatedAt) {}

  public List<AttributionRow> attributions(String runId) {
    return jdbc.query(
        "select receiver_attempt_id, dependency_node_id, run_id, model_call_id, attribution_status,"
            + " raw_chars, injected_chars, estimated_tokens, excerpt_preview, created_at, updated_at"
            + " from workflow_handoff_context_attributions where run_id = ?",
        (resultSet, index) ->
            new AttributionRow(
                resultSet.getString("receiver_attempt_id"),
                resultSet.getString("dependency_node_id"),
                resultSet.getString("run_id"),
                resultSet.getString("model_call_id"),
                resultSet.getString("attribution_status"),
                resultSet.getInt("raw_chars"),
                resultSet.getInt("injected_chars"),
                (Integer) resultSet.getObject("estimated_tokens"),
                resultSet.getString("excerpt_preview"),
                resultSet.getString("created_at"),
                resultSet.getString("updated_at")),
        runId);
  }

  /** 某次接收尝试对某个依赖的归因；缺失时返回空。 */
  public java.util.Optional<AttributionRow> attribution(
      String receiverAttemptId, String dependencyNodeId) {
    return attributionsById(receiverAttemptId).stream()
        .filter(row -> row.dependencyNodeId().equals(dependencyNodeId))
        .findFirst();
  }

  private List<AttributionRow> attributionsById(String receiverAttemptId) {
    return jdbc.query(
        "select receiver_attempt_id, dependency_node_id, run_id, model_call_id, attribution_status,"
            + " raw_chars, injected_chars, estimated_tokens, excerpt_preview, created_at, updated_at"
            + " from workflow_handoff_context_attributions where receiver_attempt_id = ?",
        (resultSet, index) ->
            new AttributionRow(
                resultSet.getString("receiver_attempt_id"),
                resultSet.getString("dependency_node_id"),
                resultSet.getString("run_id"),
                resultSet.getString("model_call_id"),
                resultSet.getString("attribution_status"),
                resultSet.getInt("raw_chars"),
                resultSet.getInt("injected_chars"),
                (Integer) resultSet.getObject("estimated_tokens"),
                resultSet.getString("excerpt_preview"),
                resultSet.getString("created_at"),
                resultSet.getString("updated_at")),
        receiverAttemptId);
  }

  /** 写入逐调用清理凭证；同一调用重复清理不产生新凭证。 */
  public boolean recordPurge(String modelCallId, String runId) {
    if (purged(modelCallId)) return false;
    int inserted =
        jdbc.update(
            "insert into model_call_payload_purges(model_call_id, run_id, purged_at)"
                + " values (?,?,?)",
            modelCallId,
            runId,
            WorkbenchTime.now());
    return inserted == 1;
  }

  public boolean purged(String modelCallId) {
    var count =
        jdbc.queryForObject(
            "select count(*) from model_call_payload_purges where model_call_id = ?",
            Integer.class,
            modelCallId);
    return count != null && count > 0;
  }

  public Map<String, String> purges(String runId) {
    var result = new java.util.LinkedHashMap<String, String>();
    jdbc.query(
        "select model_call_id, purged_at from model_call_payload_purges where run_id = ?",
        resultSet -> {
          result.put(resultSet.getString("model_call_id"), resultSet.getString("purged_at"));
        },
        runId);
    return Map.copyOf(result);
  }

  /** 只用于测试：清空某运行的归因与凭证。 */
  public void deleteRun(String runId) {
    jdbc.update("delete from workflow_handoff_context_attributions where run_id = ?", runId);
    jdbc.update("delete from model_call_payload_purges where run_id = ?", runId);
  }
}
