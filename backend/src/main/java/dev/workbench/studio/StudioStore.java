package dev.workbench.studio;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.domain.WorkbenchIds;
import dev.workbench.domain.WorkbenchTime;
import dev.workbench.studio.BlueprintModels.Budget;
import dev.workbench.studio.BlueprintModels.Draft;
import dev.workbench.studio.BlueprintModels.Edge;
import dev.workbench.studio.BlueprintModels.HandoffContract;
import dev.workbench.studio.BlueprintModels.ModelOverride;
import dev.workbench.studio.BlueprintModels.Node;
import dev.workbench.studio.BlueprintModels.RevisionEdge;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 蓝图的持久化。
 *
 * <p>刻意使用 JDBC 而不是 JPA：条件更新（{@code expectedDraftSha256}）、行锁（{@code SELECT ... FOR UPDATE}）
 * 与复合外键子表批量写入都必须是可逐句核对的 SQL，ORM 的延迟刷写会让「0 行即 409」这类并发契约难以证明。
 */
@Component
public class StudioStore {
  private final JdbcTemplate jdbc;
  private final ObjectMapper json;

  public StudioStore(JdbcTemplate jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /** 蓝图行；{@code draftGraphJson} 为原始 JSON，解析由调用方负责。 */
  public record BlueprintRow(
      String id,
      String ownerScopeKey,
      String name,
      String description,
      String status,
      int currentVersion,
      String draftGraphJson,
      String draftSha256,
      String createdAt,
      String updatedAt,
      String archivedAt) {}

  public String insert(
      String ownerScopeKey, String name, String description, Draft draft, String draftSha256) {
    String id = WorkbenchIds.newId();
    String now = WorkbenchTime.now();
    jdbc.update(
        "insert into workflow_blueprints(id, owner_scope_key, name, description, status,"
            + " current_version, draft_graph_json, draft_sha256, created_at, updated_at)"
            + " values (?,?,?,?,'DRAFT',0,?,?,?,?)",
        id,
        ownerScopeKey,
        name,
        description,
        BlueprintGraph.write(json, draft),
        draftSha256,
        now,
        now);
    return id;
  }

  public Optional<BlueprintRow> find(String id, String ownerScopeKey) {
    var rows =
        jdbc.query(
            "select id, owner_scope_key, name, description, status, current_version,"
                + " draft_graph_json, draft_sha256, created_at, updated_at, archived_at"
                + " from workflow_blueprints where id = ? and owner_scope_key = ?",
            (resultSet, index) ->
                new BlueprintRow(
                    resultSet.getString("id"),
                    resultSet.getString("owner_scope_key"),
                    resultSet.getString("name"),
                    resultSet.getString("description"),
                    resultSet.getString("status"),
                    resultSet.getInt("current_version"),
                    resultSet.getString("draft_graph_json"),
                    resultSet.getString("draft_sha256"),
                    resultSet.getString("created_at"),
                    resultSet.getString("updated_at"),
                    resultSet.getString("archived_at")),
            id,
            ownerScopeKey);
    return rows.stream().findFirst();
  }

  public List<BlueprintRow> list(String ownerScopeKey) {
    return jdbc.query(
        "select id, owner_scope_key, name, description, status, current_version, draft_graph_json,"
            + " draft_sha256, created_at, updated_at, archived_at from workflow_blueprints"
            + " where owner_scope_key = ? order by updated_at desc",
        (resultSet, index) ->
            new BlueprintRow(
                resultSet.getString("id"),
                resultSet.getString("owner_scope_key"),
                resultSet.getString("name"),
                resultSet.getString("description"),
                resultSet.getString("status"),
                resultSet.getInt("current_version"),
                resultSet.getString("draft_graph_json"),
                resultSet.getString("draft_sha256"),
                resultSet.getString("created_at"),
                resultSet.getString("updated_at"),
                resultSet.getString("archived_at")),
        ownerScopeKey);
  }

  /**
   * 条件更新：只有归属正确、未归档且草稿摘要仍等于调用方期望值时才写入。
   *
   * @return 影响行数；0 表示并发改写或已归档，调用方必须返回 409
   */
  public int updateIfDigestMatches(
      String id,
      String ownerScopeKey,
      String expectedDraftSha256,
      String name,
      String description,
      Draft draft,
      String draftSha256) {
    return jdbc.update(
        "update workflow_blueprints set name = ?, description = ?, draft_graph_json = ?,"
            + " draft_sha256 = ?, updated_at = ? where id = ? and owner_scope_key = ?"
            + " and status <> 'ARCHIVED' and draft_sha256 = ?",
        name,
        description,
        BlueprintGraph.write(json, draft),
        draftSha256,
        WorkbenchTime.now(),
        id,
        ownerScopeKey,
        expectedDraftSha256);
  }

  /** 发布前锁行：并发 publish 与 archive 必须互斥。 */
  public Optional<BlueprintRow> lock(String id, String ownerScopeKey) {
    var rows =
        jdbc.query(
            "select id, owner_scope_key, name, description, status, current_version,"
                + " draft_graph_json, draft_sha256, created_at, updated_at, archived_at"
                + " from workflow_blueprints where id = ? and owner_scope_key = ? for update",
            (resultSet, index) ->
                new BlueprintRow(
                    resultSet.getString("id"),
                    resultSet.getString("owner_scope_key"),
                    resultSet.getString("name"),
                    resultSet.getString("description"),
                    resultSet.getString("status"),
                    resultSet.getInt("current_version"),
                    resultSet.getString("draft_graph_json"),
                    resultSet.getString("draft_sha256"),
                    resultSet.getString("created_at"),
                    resultSet.getString("updated_at"),
                    resultSet.getString("archived_at")),
            id,
            ownerScopeKey);
    return rows.stream().findFirst();
  }

  /** 写入不可变版本与全部规范化子表；调用方必须已持有行锁。 */
  public void insertVersion(
      String blueprintId,
      int version,
      String requiredScope,
      int maxAttempts,
      String graphSha256,
      Draft snapshot) {
    String now = WorkbenchTime.now();
    jdbc.update(
        "insert into workflow_blueprint_versions(blueprint_id, version, required_scope,"
            + " max_attempts, graph_sha256, snapshot_json, created_at) values (?,?,?,?,?,?,?)",
        blueprintId,
        version,
        requiredScope,
        maxAttempts,
        graphSha256,
        BlueprintGraph.write(json, snapshot),
        now);
    int sequence = 0;
    for (var node : snapshot.nodes()) {
      jdbc.update(
          "insert into workflow_blueprint_nodes(id, blueprint_id, version, sequence, node_key,"
              + " label, semantic_role, agent_kind, definition_id, definition_version,"
              + " read_patterns_json, write_patterns_json, outputs_json, budget_json,"
              + " model_override_json, breakpoint_before, pos_x, pos_y)"
              + " values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
          WorkbenchIds.newId(),
          blueprintId,
          version,
          sequence++,
          node.key(),
          node.label(),
          node.semanticRole(),
          node.agentKind(),
          node.definitionId(),
          node.definitionVersion(),
          toJson(node.readPatterns()),
          toJson(node.writePatterns()),
          toJson(node.outputs()),
          node.budget() == null ? null : toJson(node.budget()),
          node.modelOverride() == null ? null : toJson(node.modelOverride()),
          node.breakpointBefore(),
          node.posX(),
          node.posY());
    }
    for (var edge : snapshot.edges()) {
      jdbc.update(
          "insert into workflow_blueprint_edges(id, blueprint_id, version, from_node_key,"
              + " to_node_key, handoff_contract_json, breakpoint_on_handoff) values (?,?,?,?,?,?,?)",
          WorkbenchIds.newId(),
          blueprintId,
          version,
          edge.from(),
          edge.to(),
          edge.handoffContract() == null ? null : toJson(edge.handoffContract()),
          edge.breakpointOnHandoff());
    }
    for (var edge : snapshot.revisionEdges()) {
      jdbc.update(
          "insert into workflow_blueprint_revision_edges(id, blueprint_id, version,"
              + " reviewer_node_key, target_node_key, max_revisions) values (?,?,?,?,?,?)",
          WorkbenchIds.newId(),
          blueprintId,
          version,
          edge.reviewer(),
          edge.target(),
          edge.maxRevisions());
    }
    int updated =
        jdbc.update(
            "update workflow_blueprints set current_version = ?, status = 'PUBLISHED',"
                + " updated_at = ? where id = ? and status <> 'ARCHIVED'",
            version,
            now,
            blueprintId);
    if (updated != 1) throw new IllegalStateException("蓝图在发布过程中被归档，版本未生效。");
  }

  /** 归档：不删除历史版本，仅置状态与时间。 */
  public int archive(String id, String ownerScopeKey) {
    String now = WorkbenchTime.now();
    return jdbc.update(
        "update workflow_blueprints set status = 'ARCHIVED', archived_at = ?, updated_at = ?"
            + " where id = ? and owner_scope_key = ? and status <> 'ARCHIVED'",
        now,
        now,
        id,
        ownerScopeKey);
  }

  public record VersionRow(
      String blueprintId,
      int version,
      String requiredScope,
      int maxAttempts,
      String graphSha256,
      String snapshotJson,
      String createdAt) {}

  public List<VersionRow> versions(String blueprintId) {
    return jdbc.query(
        "select blueprint_id, version, required_scope, max_attempts, graph_sha256, snapshot_json,"
            + " created_at from workflow_blueprint_versions where blueprint_id = ?"
            + " order by version desc",
        (resultSet, index) ->
            new VersionRow(
                resultSet.getString("blueprint_id"),
                resultSet.getInt("version"),
                resultSet.getString("required_scope"),
                resultSet.getInt("max_attempts"),
                resultSet.getString("graph_sha256"),
                resultSet.getString("snapshot_json"),
                resultSet.getString("created_at")),
        blueprintId);
  }

  public Optional<VersionRow> version(String blueprintId, int version) {
    return versions(blueprintId).stream()
        .filter(row -> row.version() == version)
        .findFirst();
  }

  /**
   * 启动幂等：同一 {@code (owner, clientRequestId)} 只允许一条记录。
   *
   * @return 已存在时返回原记录；否则插入并返回新记录
   */
  public Optional<LaunchRow> findLaunch(String ownerScopeKey, String clientRequestId) {
    return jdbc
        .query(
            "select id, owner_scope_key, client_request_id, request_sha256, blueprint_id, version,"
                + " run_id, created_at from workflow_blueprint_launches"
                + " where owner_scope_key = ? and client_request_id = ?",
            (resultSet, index) ->
                new LaunchRow(
                    resultSet.getString("id"),
                    resultSet.getString("owner_scope_key"),
                    resultSet.getString("client_request_id"),
                    resultSet.getString("request_sha256"),
                    resultSet.getString("blueprint_id"),
                    resultSet.getInt("version"),
                    resultSet.getString("run_id"),
                    resultSet.getString("created_at")),
            ownerScopeKey,
            clientRequestId)
        .stream()
        .findFirst();
  }

  public void insertLaunch(
      String ownerScopeKey,
      String clientRequestId,
      String requestSha256,
      String blueprintId,
      int version,
      String runId) {
    jdbc.update(
        "insert into workflow_blueprint_launches(id, owner_scope_key, client_request_id,"
            + " request_sha256, blueprint_id, version, run_id, created_at)"
            + " values (?,?,?,?,?,?,?,?)",
        WorkbenchIds.newId(),
        ownerScopeKey,
        clientRequestId,
        requestSha256,
        blueprintId,
        version,
        runId,
        WorkbenchTime.now());
  }

  public record LaunchRow(
      String id,
      String ownerScopeKey,
      String clientRequestId,
      String requestSha256,
      String blueprintId,
      int version,
      String runId,
      String createdAt) {}

  /** 供诊断使用：统计某蓝图的规范化子表行数。 */
  public Map<String, Integer> counts(String blueprintId, int version) {
    var counts = new LinkedHashMap<String, Integer>();
    counts.put(
        "nodes",
        jdbc.queryForObject(
            "select count(*) from workflow_blueprint_nodes where blueprint_id = ? and version = ?",
            Integer.class,
            blueprintId,
            version));
    counts.put(
        "edges",
        jdbc.queryForObject(
            "select count(*) from workflow_blueprint_edges where blueprint_id = ? and version = ?",
            Integer.class,
            blueprintId,
            version));
    counts.put(
        "revisionEdges",
        jdbc.queryForObject(
            "select count(*) from workflow_blueprint_revision_edges"
                + " where blueprint_id = ? and version = ?",
            Integer.class,
            blueprintId,
            version));
    return counts;
  }

  private String toJson(Object value) {
    try {
      return json.writeValueAsString(value);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("蓝图子表 JSON 无法序列化。", e);
    }
  }

  /** 读取版本的规范化节点/边/回边，用于启动时构建计划。 */
  public record StoredGraph(Draft snapshot) {}

  public StoredGraph storedGraph(VersionRow row) {
    return new StoredGraph(BlueprintGraph.read(json, row.snapshotJson()));
  }

  /**
   * 从规范化子表重建草案：启动物化只消费子表，不再反序列化 {@code snapshot_json}。
   *
   * <p>名称/描述来自蓝图主表，范围/尝试上限来自版本行；节点、边与反思回边全部按序读取子表。
   * 调用方必须用重建结果的摘要与版本行 {@code graph_sha256} 比对，发现篡改即拒绝启动。
   */
  public StoredGraph normalizedGraph(VersionRow row) {
    var blueprint =
        jdbc.queryForMap(
            "select name, description from workflow_blueprints where id = ?", row.blueprintId());
    var nodes =
        jdbc.query(
            "select node_key, label, semantic_role, agent_kind, definition_id, definition_version,"
                + " read_patterns_json, write_patterns_json, outputs_json, budget_json,"
                + " model_override_json, breakpoint_before, pos_x, pos_y"
                + " from workflow_blueprint_nodes where blueprint_id = ? and version = ?"
                + " order by sequence",
            (resultSet, index) ->
                new Node(
                    resultSet.getString("node_key"),
                    resultSet.getString("label"),
                    resultSet.getString("semantic_role"),
                    resultSet.getString("agent_kind"),
                    resultSet.getString("definition_id"),
                    resultSet.getObject("definition_version") == null
                        ? null
                        : resultSet.getInt("definition_version"),
                    readList(resultSet.getString("read_patterns_json")),
                    readList(resultSet.getString("write_patterns_json")),
                    readList(resultSet.getString("outputs_json")),
                    readValue(resultSet.getString("budget_json"), Budget.class),
                    readValue(resultSet.getString("model_override_json"), ModelOverride.class),
                    resultSet.getBoolean("breakpoint_before"),
                    resultSet.getObject("pos_x") == null ? null : resultSet.getInt("pos_x"),
                    resultSet.getObject("pos_y") == null ? null : resultSet.getInt("pos_y")),
            row.blueprintId(),
            row.version());
    var edges =
        jdbc.query(
            "select from_node_key, to_node_key, handoff_contract_json, breakpoint_on_handoff"
                + " from workflow_blueprint_edges where blueprint_id = ? and version = ?"
                + " order by from_node_key, to_node_key",
            (resultSet, index) ->
                new Edge(
                    resultSet.getString("from_node_key"),
                    resultSet.getString("to_node_key"),
                    readValue(resultSet.getString("handoff_contract_json"), HandoffContract.class),
                    resultSet.getBoolean("breakpoint_on_handoff")),
            row.blueprintId(),
            row.version());
    var revisions =
        jdbc.query(
            "select reviewer_node_key, target_node_key, max_revisions"
                + " from workflow_blueprint_revision_edges where blueprint_id = ? and version = ?"
                + " order by reviewer_node_key",
            (resultSet, index) ->
                new RevisionEdge(
                    resultSet.getString("reviewer_node_key"),
                    resultSet.getString("target_node_key"),
                    resultSet.getInt("max_revisions")),
            row.blueprintId(),
            row.version());
    return new StoredGraph(
        new Draft(
            String.valueOf(blueprint.get("name")),
            blueprint.get("description") == null ? null : String.valueOf(blueprint.get("description")),
            row.requiredScope(),
            row.maxAttempts(),
            nodes,
            edges,
            revisions));
  }

  private List<String> readList(String value) {
    if (value == null || value.isBlank()) return List.of();
    try {
      return json.readValue(value, new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("蓝图子表列表 JSON 损坏。", e);
    }
  }

  private <T> T readValue(String value, Class<T> type) {
    if (value == null || value.isBlank()) return null;
    try {
      return json.readValue(value, type);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("蓝图子表 JSON 损坏。", e);
    }
  }

  /** 只用于测试：清空某账号的全部蓝图（按外键顺序）。 */
  public void deleteOwner(String ownerScopeKey) {
    var ids =
        jdbc.queryForList(
            "select id from workflow_blueprints where owner_scope_key = ?", String.class, ownerScopeKey);
    for (String id : new ArrayList<>(ids)) {
      jdbc.update(
          "delete from workflow_blueprint_revision_edges where blueprint_id = ?", id);
      jdbc.update("delete from workflow_blueprint_edges where blueprint_id = ?", id);
      jdbc.update("delete from workflow_blueprint_nodes where blueprint_id = ?", id);
      jdbc.update("delete from workflow_blueprint_versions where blueprint_id = ?", id);
      jdbc.update("delete from workflow_blueprints where id = ?", id);
    }
  }
}
