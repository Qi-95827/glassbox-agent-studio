package dev.workbench.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.workbench.persistence.migration.LegacySchemaColumnCallback;
import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 逐段升级：只升级新增段（H2 V18→V21 / PG V8→V11），旧行必须保留且新约束立即生效。
 *
 * <p>PG 用例在独立 schema 中执行，绝不触碰 {@code public} 或既有数据。
 */
class SchemaSegmentUpgradeTest {
  private static JdbcTemplate h2(String name) {
    String url = "jdbc:h2:mem:" + name + "-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    return new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
  }

  private static Flyway h2Flyway(JdbcTemplate db, String target) {
    return Flyway.configure()
        .dataSource(db.getDataSource())
        .locations("classpath:db/migration")
        .baselineOnMigrate(true)
        .baselineVersion("0")
        .target(MigrationVersion.fromVersion(target))
        .callbacks(new LegacySchemaColumnCallback())
        .load();
  }

  @Test
  void h2UpgradeFromV18KeepsLegacyRowsAndAppliesNewConstraints() {
    var db = h2("segment-h2");
    h2Flyway(db, "18").migrate();
    db.update(
        "INSERT INTO workflow_plan_controls(run_id, execution_mode, breakpoints_json, updated_at)"
            + " VALUES (?,?,?,?)",
        "legacy-run-1",
        "STEP_TEACHING",
        "[]",
        "2026-01-01T00:00:00Z");

    h2Flyway(db, "21").migrate();

    assertEquals(
        1,
        db.queryForObject(
            "SELECT COUNT(*) FROM workflow_plan_controls WHERE run_id = 'legacy-run-1'",
            Integer.class),
        "升级不得删除既有运行控制行");
    assertEquals(
        1,
        db.queryForObject(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES"
                + " WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_NAME='WORKFLOW_BLUEPRINT_NODES'",
            Integer.class));
    assertEquals(
        1,
        db.queryForObject(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES"
                + " WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_NAME='WORKFLOW_HANDOFF_CONTEXT_ATTRIBUTIONS'",
            Integer.class));
    assertThrows(
        DataAccessException.class,
        () ->
            db.update(
                "INSERT INTO workflow_plan_controls(run_id, execution_mode, breakpoints_json, updated_at)"
                    + " VALUES (?,?,?,?)",
                "legacy-run-1",
                "PARALLEL",
                "[]",
                "2026-01-02T00:00:00Z"),
        "主键约束必须在新旧版本都生效");
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "WORKBENCH_PG_TEST", matches = "true")
  void postgresUpgradeFromV8KeepsLegacyRowsInIsolatedSchema() throws Exception {
    String url =
        System.getenv()
            .getOrDefault("WORKBENCH_PG_URL", "jdbc:postgresql://127.0.0.1:5432/workbench");
    String user = System.getenv().getOrDefault("WORKBENCH_PG_USER", "workbench");
    String password = System.getenv().getOrDefault("WORKBENCH_PG_PASSWORD", "workbench");
    String schema = "segment_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    var dataSource = new DriverManagerDataSource(url, user, password);
    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration-pg")
        .schemas(schema)
        .defaultSchema(schema)
        .cleanDisabled(false)
        .target(MigrationVersion.fromVersion("8"))
        .load()
        .migrate();
    var db = new JdbcTemplate(dataSource);
    db.update(
        "INSERT INTO " + schema + ".workflow_plan_controls(run_id, execution_mode,"
            + " breakpoints_json, updated_at) VALUES (?,?,?,?)",
        "legacy-pg-run",
        "STEP_TEACHING",
        "[]",
        "2026-01-01T00:00:00Z");
    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration-pg")
        .schemas(schema)
        .defaultSchema(schema)
        .target(MigrationVersion.fromVersion("11"))
        .load()
        .migrate();
    try {
      assertEquals(
          1,
          db.queryForObject(
              "SELECT COUNT(*) FROM " + schema + ".workflow_plan_controls"
                  + " WHERE run_id = 'legacy-pg-run'",
              Integer.class));
      assertEquals(
          3,
          db.queryForObject(
              "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = ?"
                  + " AND table_name IN ('workflow_blueprints','workflow_handoff_context_attributions',"
                  + " 'private_agent_versions')",
              Integer.class,
              schema));
      assertThrows(
          DataAccessException.class,
          () ->
              db.update(
                  "INSERT INTO " + schema + ".workflow_plan_controls(run_id, execution_mode,"
                      + " breakpoints_json, updated_at) VALUES (?,?,?,?)",
                  "legacy-pg-run",
                  "PARALLEL",
                  "[]",
                  "2026-01-02T00:00:00Z"));
      try (var connection = DriverManager.getConnection(url, user, password)) {
        assertTrue(connection.isValid(1));
      }
    } finally {
      Flyway.configure()
          .dataSource(dataSource)
          .schemas(schema)
          .defaultSchema(schema)
          .cleanDisabled(false)
          .load()
          .clean();
    }
  }
}
