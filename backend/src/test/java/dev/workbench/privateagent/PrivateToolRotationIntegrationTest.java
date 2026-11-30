package dev.workbench.privateagent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
  @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
  private dev.workbench.persistence.repository.PrivateToolVersionRepository toolVersions;

  private dev.workbench.framework.tool.PrivateToolSpec httpSpec(String toolId, int secretVersion) {
    return dev.workbench.framework.tool.PrivateToolSpec.parse(
        new com.fasterxml.jackson.databind.ObjectMapper(),
        toolId,
        "轮换工具",
        "测试轮换",
        "HTTP",
        dev.workbench.framework.tool.PrivateToolSpec.PROTOCOL_V2,
        "HIGH",
        "[]",
        CONFIG,
        secretVersion);
  }

  @Test
  void revokedSecretBlocksDeliveryBeforeAnyHttpRequest() throws Exception {
    var created =
        tools.createTool(
            new PrivateComponentModels.ToolRequest(
                "撤销工具", "测试撤销", "HTTP", List.of(), "v2", "HIGH", CONFIG, secret("one"), null));
    String id = created.id();
    tools.publishTool(id);
    int revoked = ((Number) jdbc.queryForObject(
                "SELECT secret_version FROM private_tool_versions WHERE tool_id = ?",
                Object.class,
                id))
            .intValue();
    tools.rotateSecret(id, secret("two"), null);

    var guard = org.mockito.Mockito.mock(dev.workbench.framework.outbound.ToolHttpRequestGuard.class);
    var client = org.mockito.Mockito.mock(dev.workbench.framework.outbound.PinnedOutboundHttpClient.class);
    org.mockito.Mockito.when(
            guard.validate(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong()))
        .thenReturn(org.mockito.Mockito.mock(dev.workbench.framework.outbound.ValidatedTarget.class));
    var adapter =
        new dev.workbench.infrastructure.agentscope.HttpPrivateToolAdapter(
            guard,
            client,
            secrets,
            org.mockito.Mockito.mock(
                dev.workbench.persistence.repository.PrivateToolVersionRepository.class),
            new com.fasterxml.jackson.databind.ObjectMapper());
    var spec = httpSpec(id, revoked);
    var grant =
        new dev.workbench.framework.tool.EffectiveToolGrant(
            "http_private",
            dev.workbench.domain.ToolKind.PRIVATE_HTTP,
            dev.workbench.framework.tool.EffectiveToolGrant.SOURCE_PRIVATE,
            id,
            1,
            spec.specSha256(),
            dev.workbench.framework.tool.ToolEffect.READ_ONLY,
            dev.workbench.framework.tool.ToolRiskLevel.HIGH,
            List.of(),
            List.of());
    var revokedError =
        assertThrows(
            RuntimeException.class,
            () ->
                adapter.execute(
                    grant,
                    spec,
                    Map.of("pathParams", "{}", "query", "{}"),
                    () -> {}));
    assertTrue(
        String.valueOf(revokedError.getMessage()).contains("撤销")
            || String.valueOf(revokedError.getMessage()).contains("未发送"),
        "拒绝必须返回凭据撤销原因：" + revokedError.getMessage());
    org.mockito.Mockito.verify(client, org.mockito.Mockito.never())
        .send(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
  }

  @Test
  void rotationRollbackKeepsOldSecretAndVersion() {
    var created =
        tools.createTool(
            new PrivateComponentModels.ToolRequest(
                "回滚工具", "测试回滚", "HTTP", List.of(), "v2", "HIGH", CONFIG, secret("one"), null));
    String id = created.id();
    tools.publishTool(id);
    int versionBefore = ((Number) jdbc.queryForObject(
                "SELECT secret_version FROM private_tool_versions WHERE tool_id = ?",
                Object.class,
                id))
            .intValue();
    org.mockito.Mockito.doThrow(new IllegalStateException("强制发布失败"))
        .when(toolVersions)
        .saveAndFlush(org.mockito.ArgumentMatchers.any());
    try {
      assertThrows(RuntimeException.class, () -> tools.rotateSecret(id, secret("two"), null));
    } finally {
      org.mockito.Mockito.reset(toolVersions);
    }
    secrets.requireLive(id, versionBefore);
    assertEquals(
        1,
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM private_tool_versions WHERE tool_id = ?", Integer.class, id),
        "回滚后不得留下新版本");
    assertEquals(
        1,
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM private_tool_secret_versions WHERE tool_id = ?",
            Integer.class,
            id),
        "回滚后不得留下新凭据版本");
  }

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
