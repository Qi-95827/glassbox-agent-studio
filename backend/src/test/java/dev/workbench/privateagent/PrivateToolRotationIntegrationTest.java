package dev.workbench.privateagent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.workbench.app.WorkbenchApplication;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 凭据轮换闭环：同一事务内撤销旧版本、写入新版本并发布引用新凭据的新工具版本。
 *
 * <p>写锁在事务外层持有到提交之后，因此轮换返回时新版本已可见、旧版本已不可用。
 */
@SpringBootTest(
    classes = WorkbenchApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:private_tool_rotation;DB_CLOSE_DELAY=-1",
      "workbench.workspace-root=${java.io.tmpdir}/agent-workbench-rotation"
    })
class PrivateToolRotationIntegrationTest {
  private static final String CONFIG =
      "{\"origin\":\"https://api.example.com\",\"method\":\"GET\",\"pathTemplate\":\"/v1/x\","
          + "\"allowedQueryKeys\":[],\"allowedPathPatterns\":[],\"maxBytes\":1024,"
          + "\"timeoutMs\":5000,\"maxResponseBytes\":4096}";

  @Autowired private PrivateToolConfigService tools;
  @Autowired private PrivateToolSecretService secrets;
  @Autowired private JdbcTemplate jdbc;

  private static String secret(String token) {
    return "{\"headers\":{\"Authorization\":\"Bearer " + token + "\"}}";
  }

  @Test
  void rotationPublishesNewVersionInSameTransactionAndRevokesOldSecret() {
    var created =
        tools.createTool(
            new PrivateComponentModels.ToolRequest(
                "轮换工具", "测试轮换", "HTTP", List.of(), "v2", "HIGH", CONFIG, secret("one"), null));
    String id = created.id();
    tools.publishTool(id);

    var before =
        jdbc.queryForList(
            "SELECT version, secret_version, spec_sha256 FROM private_tool_versions"
                + " WHERE tool_id = ? ORDER BY version",
            id);
    assertEquals(1, before.size());
    int firstSecret = ((Number) before.getFirst().get("SECRET_VERSION")).intValue();
    String firstSha = String.valueOf(before.getFirst().get("SPEC_SHA256"));

    var rotated = tools.rotateSecret(id, secret("two"), null);
    assertEquals(2, rotated.currentVersion(), "轮换必须发布新版本");

    List<Map<String, Object>> after =
        jdbc.queryForList(
            "SELECT version, secret_version, spec_sha256 FROM private_tool_versions"
                + " WHERE tool_id = ? ORDER BY version",
            id);
    assertEquals(2, after.size(), "轮换后应有两个版本");
    int newSecret = ((Number) after.getLast().get("SECRET_VERSION")).intValue();
    String newSha = String.valueOf(after.getLast().get("SPEC_SHA256"));
    assertNotEquals(firstSha, newSha, "新版本规格摘要必须变化");
    assertNotEquals(firstSecret, newSecret, "新版本必须引用新凭据版本");

    secrets.requireLive(id, newSecret);
    assertThrows(
        IllegalStateException.class,
        () -> secrets.requireLive(id, firstSecret),
        "旧凭据版本必须在同一事务内被撤销");

    assertEquals(
        1,
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM private_tool_secret_versions WHERE tool_id = ? AND revoked_at IS NOT NULL",
            Integer.class,
            id),
        "旧凭据版本必须标记撤销");
    assertEquals(
        2,
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM private_tool_secret_versions WHERE tool_id = ?",
            Integer.class,
            id));
  }
}
