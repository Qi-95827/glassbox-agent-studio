package dev.workbench.infrastructure.agentscope;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.domain.ToolKind;
import dev.workbench.framework.outbound.PinnedOutboundHttpClient;
import dev.workbench.framework.outbound.ToolHttpRequestGuard;
import dev.workbench.framework.outbound.ValidatedTarget;
import dev.workbench.framework.tool.EffectiveToolGrant;
import dev.workbench.framework.tool.PrivateToolSpec;
import dev.workbench.framework.tool.ToolEffect;
import dev.workbench.framework.tool.ToolRiskLevel;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.junit.jupiter.api.Test;

/**
 * 凭据写锁被占用时，发送方必须在单调总截止时间内放弃，且不得发出任何请求。
 */
class HttpPrivateToolAdapterLockTimeoutTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String CONFIG =
      "{\"origin\":\"https://api.example.com\",\"method\":\"GET\",\"pathTemplate\":\"/v1/x\","
          + "\"allowedQueryKeys\":[],\"allowedPathPatterns\":[],\"maxBytes\":1024,"
          + "\"timeoutMs\":150,\"maxResponseBytes\":4096}";

  @Test
  void readLockIsAbandonedWhenWriteLockIsHeldPastDeadline() throws Exception {
    var guard = mock(ToolHttpRequestGuard.class);
    var client = mock(PinnedOutboundHttpClient.class);
    var secrets = mock(dev.workbench.framework.tool.PrivateToolCredentialPort.class);
    var toolVersions =
        mock(dev.workbench.persistence.repository.PrivateToolVersionRepository.class);
    var lock = new ReentrantReadWriteLock();
    when(secrets.lockFor("tool-1")).thenReturn(lock);
    when(guard.validate(any(), any(), any(), anyLong())).thenReturn(mock(ValidatedTarget.class));
    var adapter = new HttpPrivateToolAdapter(guard, client, secrets, toolVersions, JSON);
    var spec =
        PrivateToolSpec.parse(
            JSON,
            "tool-1",
            "携密工具",
            "读取",
            "HTTP",
            PrivateToolSpec.PROTOCOL_V2,
            "HIGH",
            "[]",
            CONFIG,
            1);
    var grant =
        new EffectiveToolGrant(
            "http_private",
            ToolKind.PRIVATE_HTTP,
            EffectiveToolGrant.SOURCE_PRIVATE,
            "tool-1",
            1,
            spec.specSha256(),
            ToolEffect.READ_ONLY,
            ToolRiskLevel.HIGH,
            List.of(),
            List.of());

    // ReentrantReadWriteLock 允许持写锁的同一线程降级读锁，必须由**另一个线程**持有写锁才能制造阻塞。
    var held = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var holder =
        new Thread(
            () -> {
              lock.writeLock().lock();
              held.countDown();
              try {
                release.await();
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
              } finally {
                lock.writeLock().unlock();
              }
            });
    holder.start();
    try {
      assertTrue(held.await(2, java.util.concurrent.TimeUnit.SECONDS), "写锁必须已由另一线程持有");
      long started = System.nanoTime();
      var failure =
          assertThrows(
              IllegalStateException.class,
              () ->
                  adapter.execute(
                      grant, spec, Map.of("pathParams", "{}", "query", "{}"), () -> {}));
      long elapsedMillis =
          java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
      assertTrue(
          failure.getMessage() != null && failure.getMessage().contains("凭据锁"),
          "必须是锁获取超时：" + failure.getMessage());
      assertTrue(elapsedMillis < 5000, "必须在总截止时间附近退出，实际 " + elapsedMillis + "ms");
    } finally {
      release.countDown();
      holder.join(2000);
    }
    verify(client, never()).send(any(), any(), any(), any(), any(), any());
  }
}
