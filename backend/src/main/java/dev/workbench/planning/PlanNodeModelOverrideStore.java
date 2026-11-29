package dev.workbench.planning;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.framework.workflow.plan.CandidateRunPlan;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 节点模型覆盖的唯一读取入口。
 *
 * <p>覆盖在启动物化时写入 {@code plan_nodes.model_override_json}；执行期只按「运行 + 节点」读取，
 * 空值或非法 JSON 明确失败，不做跨节点兜底，也不静默回退到任务级模型。
 */
@Component
public class PlanNodeModelOverrideStore {
  private final JdbcTemplate jdbc;
  private final ObjectMapper json;

  public PlanNodeModelOverrideStore(JdbcTemplate jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  public Optional<CandidateRunPlan.ModelOverride> find(String runId, String nodeId) {
    var rows =
        jdbc.queryForList(
            "SELECT model_override_json FROM plan_nodes WHERE run_id = ? AND id = ?",
            String.class,
            runId,
            nodeId);
    if (rows.isEmpty()) return Optional.empty();
    String raw = rows.getFirst();
    if (raw == null || raw.isBlank()) return Optional.empty();
    try {
      var node = json.readTree(raw);
      String mode = node.path("mode").asText(null);
      String connectionId = node.hasNonNull("connectionId") ? node.get("connectionId").asText() : null;
      return Optional.of(new CandidateRunPlan.ModelOverride(mode, connectionId));
    } catch (com.fasterxml.jackson.core.JsonProcessingException broken) {
      throw new IllegalStateException("节点模型覆盖不是合法 JSON：模型选择被拒绝。", broken);
    }
  }
}
