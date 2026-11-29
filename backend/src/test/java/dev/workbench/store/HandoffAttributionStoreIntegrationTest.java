package dev.workbench.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.workbench.app.WorkbenchApplication;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 交接归因预插与逐调用清理凭证的真实数据库语义。
 *
 * <p>断言三件事：认领期只预插一次且状态为 {@code ACCEPTED_NO_MODEL_CALL}；重复清理不产生新凭证；
 * 凭证与归因都按 {@code run_id} 可查。
 */
@SpringBootTest(
    classes = WorkbenchApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:handoff_attribution_flow;DB_CLOSE_DELAY=-1",
      "workbench.workspace-root=${java.io.tmpdir}/agent-workbench-handoff-attribution"
    })
class HandoffAttributionStoreIntegrationTest {
  @Autowired private HandoffAttributionStore store;

  @Test
  void claimInsertsOnceAndLaterCallsDoNotOverwriteFirstRow() {
    String runId = UUID.randomUUID().toString();
    String attemptId = UUID.randomUUID().toString();
    String dependency = UUID.randomUUID().toString();
    store.accept(attemptId, dependency, runId, 120);
    store.accept(attemptId, dependency, runId, 999);
    var rows = store.attributions(runId);
    assertEquals(1, rows.size(), "同一接收尝试与依赖只能有一行归因");
    var row = rows.getFirst();
    assertEquals("ACCEPTED_NO_MODEL_CALL", row.status());
    assertEquals(120, row.rawChars(), "后续调用不得覆盖首行的原始字符数");
    assertEquals(0, row.injectedChars());
    assertEquals(null, row.modelCallId());
    assertTrue(store.attribution(attemptId, dependency).isPresent());
    assertTrue(store.attribution(attemptId, UUID.randomUUID().toString()).isEmpty());
    store.deleteRun(runId);
  }

  @Test
  void excerptIsMaskedBeforePersisting() {
    String runId = UUID.randomUUID().toString();
    String attemptId = UUID.randomUUID().toString();
    String dependency = UUID.randomUUID().toString();
    store.accept(
        attemptId,
        dependency,
        runId,
        120,
        "{\"api_key\":\"sk-live-abcdef\",\"Authorization\":\"Bearer tok-123456\",\"ok\":1}");
    var row = store.attribution(attemptId, dependency).orElseThrow();
    String excerpt = row.excerptPreview();
    org.junit.jupiter.api.Assertions.assertFalse(excerpt.contains("sk-live-abcdef"));
    org.junit.jupiter.api.Assertions.assertFalse(excerpt.contains("tok-123456"));
    store.deleteRun(runId);
  }

  @Test
  void purgeReceiptIsIdempotentAndScopedByRun() {
    String runId = UUID.randomUUID().toString();
    String callId = UUID.randomUUID().toString();
    assertTrue(store.recordPurge(callId, runId), "首次清理必须写入凭证");
    assertFalse(store.recordPurge(callId, runId), "重复清理不得新增凭证");
    assertTrue(store.purged(callId));
    assertEquals(1, store.purges(runId).size());
    assertFalse(store.purged(UUID.randomUUID().toString()));
    store.deleteRun(runId);
    assertFalse(store.purged(callId));
  }
}
