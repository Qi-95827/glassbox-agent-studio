package dev.workbench.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.DriverManager;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * H2 {@code V18→V19} 专项升级：历史私有工具与 Agent 行必须原样保留，新增列必须带安全默认值。
 *
 * <p>只跑 Flyway 与轻量 JDBC，不启动完整应用上下文，避免把「迁移正确性」与业务 Bean 装配耦在一起。
 */
class LegacySchemaUpgradeV19IntegrationTest {
  private static final String TOOL_ID = "33333333-3333-4333-8333-333333333333";
  private static final String AGENT_ID = "44444444-4444-4444-8444-444444444444";

  @TempDir Path temp;

  @Test
  void v18DatabaseUpgradesToV19WithoutTouchingLegacyRows() throws Exception {
    String url =
        "jdbc:h2:file:"
            + temp.resolve("v18").toAbsolutePath().toString().replace('\\', '/')
            + ";DB_CLOSE_ON_EXIT=FALSE";
    Flyway.configure()
        .dataSource(url, "sa", "")
        .locations("classpath:db/migration")
        .target("18")
        .load()
        .migrate();
    try (var connection = DriverManager.getConnection(url, "sa", "");
        var statement = connection.createStatement()) {
      statement.executeUpdate(
          "insert into private_tools(id, owner_scope_key, name, description, executor_kind,"
              + " file_extensions_json, draft_sha256, status, current_version, created_at, updated_at)"
              + " values ('"
              + TOOL_ID
              + "', 'LOCAL', '历史只读工具', '历史声明', 'READ', '[\".js\"]', 'aa', 'PUBLISHED', 1,"
              + " '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z')");
      statement.executeUpdate(
          "insert into private_tool_versions(tool_id, version, name, description, executor_kind,"
              + " file_extensions_json, spec_sha256, created_at)"
              + " values ('"
              + TOOL_ID
              + "', 1, '历史只读工具', '历史声明', 'READ', '[\".js\"]', 'bb', '2026-01-01T00:00:00Z')");
      statement.executeUpdate(
          "insert into private_agents(id, owner_scope_key, name, description, responsibility,"
              + " permission_role, recommendable, model_mode, skill_refs_json, tool_refs_json,"
              + " draft_sha256, status, current_version, created_at, updated_at)"
              + " values ('"
              + AGENT_ID
              + "', 'LOCAL', '历史 Agent', '历史', '职责', 'ANALYST', false, 'mock', '[]', '[]', 'cc',"
              + " 'PUBLISHED', 1, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z')");
    }

    var result =
        Flyway.configure()
            .dataSource(url, "sa", "")
            .locations("classpath:db/migration")
            .load()
            .migrate();
    assertTrue(result.migrationsExecuted >= 1, "必须至少应用 V19");

    try (var connection = DriverManager.getConnection(url, "sa", "");
        var statement = connection.createStatement()) {
      try (var rows =
          statement.executeQuery(
              "select spec_protocol, risk_level, config_json, secret_version from private_tools"
                  + " where id = '"
                  + TOOL_ID
                  + "'")) {
        assertTrue(rows.next());
        assertEquals("private-tool-v1", rows.getString("spec_protocol"));
        assertEquals("LOW", rows.getString("risk_level"));
        assertNull(rows.getString("config_json"));
        assertEquals(null, rows.getObject("secret_version"));
      }
      try (var rows =
          statement.executeQuery(
              "select spec_protocol, builtin_tools_json, mcp_tool_refs_json, default_budget_json"
                  + " from private_agents where id = '"
                  + AGENT_ID
                  + "'")) {
        assertTrue(rows.next());
        assertEquals("private-agent-v1", rows.getString("spec_protocol"));
        assertEquals("[]", rows.getString("builtin_tools_json"));
        assertEquals("[]", rows.getString("mcp_tool_refs_json"));
        assertNull(rows.getString("default_budget_json"));
      }
      try (var rows =
          statement.executeQuery(
              "select count(*) from information_schema.columns"
                  + " where table_name = 'PRIVATE_TOOL_SECRET_VERSIONS'")) {
        assertTrue(rows.next());
        assertTrue(rows.getInt(1) >= 6, "凭据版本表必须建立完整列");
      }
      try (var rows =
          statement.executeQuery(
              "select count(*) from information_schema.columns where table_name ="
                  + " 'TOOL_APPROVAL_REQUESTS' and column_name in ('TOOL_SPEC_SHA256','FINAL_ARGS_SHA256')")) {
        assertTrue(rows.next());
        assertEquals(2, rows.getInt(1), "审批表必须补齐规格摘要与生效参数摘要两列");
      }
      // 已发布版本保留原摘要，不能因为升级被重算。
      try (var rows =
          statement.executeQuery(
              "select spec_sha256 from private_tool_versions where tool_id = '"
                  + TOOL_ID
                  + "' and version = 1")) {
        assertTrue(rows.next());
        assertEquals("bb", rows.getString("spec_sha256"));
      }
    }

    // 重复迁移必须幂等：不再执行任何脚本。
    var again =
        Flyway.configure()
            .dataSource(url, "sa", "")
            .locations("classpath:db/migration")
            .load()
            .migrate();
    assertEquals(0, again.migrationsExecuted, "重复启动不得重复执行迁移");
  }
}
