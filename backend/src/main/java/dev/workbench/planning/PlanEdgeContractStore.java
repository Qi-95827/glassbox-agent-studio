package dev.workbench.planning;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 运行期边契约的读写。
 *
 * <p>契约在启动物化时与节点、边一起写入，供交接透视第二列对照；读取端只按运行与边端点查询，
 * 不做跨运行兜底。摘要由调用方按规范化 JSON 计算后传入，仓储不重新计算。
 */
@Component
public class PlanEdgeContractStore {
  private final JdbcTemplate jdbc;

  public PlanEdgeContractStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** 一条边契约；{@code contractJson} 为规范化 JSON 原文。 */
  public record ContractRow(
      String fromNodeId, String toNodeId, String contractJson, String contractSha256) {}

  public void save(
      String runId, String fromNodeId, String toNodeId, String contractJson, String contractSha256) {
    jdbc.update(
        "INSERT INTO plan_edge_contracts(run_id, from_node_id, to_node_id, contract_json,"
            + " contract_sha256) VALUES (?,?,?,?,?)",
        runId,
        fromNodeId,
        toNodeId,
        contractJson,
        contractSha256);
  }

  public List<ContractRow> list(String runId) {
    return jdbc.query(
        "SELECT from_node_id, to_node_id, contract_json, contract_sha256 FROM plan_edge_contracts"
            + " WHERE run_id = ?",
        (resultSet, index) ->
            new ContractRow(
                resultSet.getString("from_node_id"),
                resultSet.getString("to_node_id"),
                resultSet.getString("contract_json"),
                resultSet.getString("contract_sha256")),
        runId);
  }

  /**
   * 来源蓝图只读引用：写入后不再修改，原蓝图后续编辑或归档不影响历史运行。
   *
   * <p>三个字段必须同时写或同时留空，避免出现「有版本没有摘要」的半成品引用。
   */
  public void saveSource(
      String runId, String blueprintId, Integer version, String graphSha256) {
    int updated =
        jdbc.update(
            "UPDATE workflow_plans SET source_blueprint_id = ?, source_blueprint_version = ?,"
                + " source_blueprint_sha256 = ? WHERE run_id = ?",
            blueprintId,
            version,
            graphSha256,
            runId);
    if (updated != 1)
      throw new IllegalStateException("来源蓝图引用未写入计划行，运行未被创建。");
  }

  public Map<String, Object> source(String runId) {
    var rows =
        jdbc.queryForList(
            "SELECT source_blueprint_id, source_blueprint_version, source_blueprint_sha256"
                + " FROM workflow_plans WHERE run_id = ?",
            runId);
    if (rows.isEmpty()) return Map.of();
    var values = new LinkedHashMap<String, Object>();
    var row = rows.getFirst();
    if (row.get("source_blueprint_id") != null) {
      values.put("blueprintId", row.get("source_blueprint_id"));
      values.put("version", row.get("source_blueprint_version"));
      values.put("graphSha256", row.get("source_blueprint_sha256"));
    }
    return Map.copyOf(values);
  }
}
