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
            + " values (?,?,?,null,'ACCEPTED_NO_MODEL_CALL',?,0,null,null,?,?)",
        receiverAttemptId,
        dependencyNodeId,
        runId,
        Math.max(0, rawChars),
        now,
        now);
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
