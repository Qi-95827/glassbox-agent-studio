package dev.workbench.privateagent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.framework.secret.SecretCipher;
import dev.workbench.persistence.entity.PrivateToolSecretVersionEntity;
import dev.workbench.persistence.repository.PrivateToolSecretVersionRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 凭据版本闭环：轮换撤销旧版本、撤销后拒绝解密、掩码摘要不含明文。
 *
 * <p>仓库使用内存假实现，事务模板用「直接执行」的桩，避免把纯并发语义的断言绑到真实数据库。
 */
class PrivateToolSecretServiceTest {
  private final ObjectMapper json = new ObjectMapper();
  private final Map<String, PrivateToolSecretVersionEntity> rows = new LinkedHashMap<>();
  private PrivateToolSecretVersionRepository repository;
  private PrivateToolSecretService service;

  @BeforeEach
  void setUp() {
    repository = Mockito.mock(PrivateToolSecretVersionRepository.class);
    when(repository.findLiveByToolId(anyString())).thenAnswer(this::live);
    when(repository.findByToolIdOrderBySecretVersionDesc(anyString())).thenAnswer(this::all);
    when(repository.findByToolIdAndSecretVersion(anyString(), anyInt()))
        .thenAnswer(
            invocation ->
                Optional.ofNullable(
                    rows.get(key(invocation.getArgument(0), invocation.getArgument(1)))));
    when(repository.save(any(PrivateToolSecretVersionEntity.class)))
        .thenAnswer(
            invocation -> {
              var entity = invocation.getArgument(0, PrivateToolSecretVersionEntity.class);
              rows.put(key(entity.getToolId(), entity.getSecretVersion()), entity);
              return entity;
            });
    when(repository.saveAndFlush(any(PrivateToolSecretVersionEntity.class)))
        .thenAnswer(
            invocation -> {
              var entity = invocation.getArgument(0, PrivateToolSecretVersionEntity.class);
              rows.put(key(entity.getToolId(), entity.getSecretVersion()), entity);
              return entity;
            });
    var transactions = Mockito.mock(TransactionTemplate.class);
    when(transactions.execute(any()))
        .thenAnswer(
            invocation -> {
              var callback =
                  invocation.getArgument(
                      0, org.springframework.transaction.support.TransactionCallback.class);
              return callback.doInTransaction(null);
            });
    service =
        new PrivateToolSecretService(
            repository, transactions, json, new SecretCipher(new byte[32]));
  }

  private List<PrivateToolSecretVersionEntity> live(
      org.mockito.invocation.InvocationOnMock invocation) {
    String toolId = invocation.getArgument(0);
    var result = new ArrayList<PrivateToolSecretVersionEntity>();
    for (var row : rows.values())
      if (row.getToolId().equals(toolId) && !row.revoked()) result.add(row);
    return result;
  }

  private List<PrivateToolSecretVersionEntity> all(
      org.mockito.invocation.InvocationOnMock invocation) {
    String toolId = invocation.getArgument(0);
    return rows.values().stream()
        .filter(row -> row.getToolId().equals(toolId))
        .sorted((left, right) -> Integer.compare(right.getSecretVersion(), left.getSecretVersion()))
        .toList();
  }

  private static String key(String toolId, int version) {
    return toolId + "#" + version;
  }

  private static String secret(String token) {
    return "{\"headers\":{\"Authorization\":\"Bearer " + token + "\"}}";
  }

  @Test
  void rotationRevokesPreviousVersionAndKeepsOnlyMaskedSummary() {
    var first = service.rotate("tool-1", secret("one"), null);
    assertEquals(1, first.secretVersion());
    assertTrue(first.revokedVersions().isEmpty());
    var second = service.rotate("tool-1", secret("two"), null);
    assertEquals(2, second.secretVersion());
    assertEquals(List.of(1), second.revokedVersions());
    assertTrue(second.maskedSummary().contains("Authorization"));
    // 掩码摘要绝不能包含明文令牌。
    assertTrue(!second.maskedSummary().contains("two"));

    var failure =
        assertThrows(
            PrivateToolSecretService.CredentialVersionRevoked.class,
            () -> service.requireLive("tool-1", 1));
    assertEquals("CREDENTIAL_VERSION_REVOKED", failure.code());
    service.requireLive("tool-1", 2);
  }

  @Test
  void liveCredentialDecryptsToHeadersAndRejectsUnknownVersion() {
    service.rotate("tool-1", secret("token"), null);
    Map<String, String> headers = service.headers("tool-1", 1);
    assertEquals("Bearer token", headers.get("Authorization"));

    var missing =
        assertThrows(
            PrivateToolSecretService.CredentialVersionRevoked.class,
            () -> service.headers("tool-1", 99));
    assertEquals("CREDENTIAL_VERSION_REVOKED", missing.code());
  }

  @Test
  void versionsViewNeverReturnsCiphertextAndIgnoresClientMask() {
    // 客户端提交的摘要字符串不可信：服务端必须根据真实凭据重新生成。
    service.rotate("tool-1", secret("token"), "Authorization **** 客户端伪造");
    var views = service.versions("tool-1");
    assertEquals(1, views.size());
    var masked = views.getFirst().maskedSummary();
    assertTrue(masked.contains("Authorization"), "摘要应包含真实请求头键名");
    assertTrue(masked.contains("****"), "摘要应保留固定掩码");
    assertTrue(!masked.contains("客户端伪造"), "不得直存客户端提交的摘要");
    assertNotNull(views.getFirst().createdAt());
    assertEquals(null, views.getFirst().revokedAt());
  }

  @Test
  void dangerousHeaderNamesAreDroppedBeforeSending() {
    service.rotate(
        "tool-1",
        "{\"headers\":{\"Host\":\"evil\",\"Content-Length\":\"999\",\"X-Api-Key\":\"k\"}}",
        null);
    Map<String, String> headers = service.headers("tool-1", 1);
    assertEquals(1, headers.size());
    assertEquals("k", headers.get("X-Api-Key"));
  }

  @Test
  void rotationWaitsForInFlightCallThatHoldsTheReadLock() throws Exception {
    service.rotate("tool-lock", "{\"headers\":{\"X-Api-Key\":\"sk-old\"}}", "sk-****old");
    var lock = service.lockFor("tool-lock");
    var inFlightStarted = new java.util.concurrent.CountDownLatch(1);
    var releaseInFlight = new java.util.concurrent.CountDownLatch(1);
    var rotationDone = new java.util.concurrent.CountDownLatch(1);
    var inFlightHeaders = new java.util.concurrent.atomic.AtomicReference<Map<String, String>>();

    var callerFailure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
    var caller =
        new Thread(
            () -> {
              lock.readLock().lock();
              try {
                inFlightHeaders.set(service.headers("tool-lock", 1));
                inFlightStarted.countDown();
                releaseInFlight.await(10, java.util.concurrent.TimeUnit.SECONDS);
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
              } catch (Throwable failure) {
                callerFailure.set(failure);
                inFlightStarted.countDown();
              } finally {
                lock.readLock().unlock();
              }
            });
    caller.start();
    assertTrue(inFlightStarted.await(5, java.util.concurrent.TimeUnit.SECONDS), "在途调用未启动："
        + callerFailure.get());
    assertEquals(
        "sk-old",
        inFlightHeaders.get() == null ? null : inFlightHeaders.get().get("X-Api-Key"),
        "在途调用必须拿到发起时的版本，异常：" + callerFailure.get());

    var rotationFailure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
    var rotator =
        new Thread(
            () -> {
              try {
                service.rotate("tool-lock", "{\"headers\":{\"X-Api-Key\":\"sk-new\"}}", "sk-****new");
              } catch (Throwable failure) {
                rotationFailure.set(failure);
              } finally {
                rotationDone.countDown();
              }
            });
    rotator.start();
    assertTrue(
        !rotationDone.await(200, java.util.concurrent.TimeUnit.MILLISECONDS),
        "轮换必须等待在途调用释放读锁，不能抢在发送前撤销旧版本");

    releaseInFlight.countDown();
    assertTrue(rotationDone.await(10, java.util.concurrent.TimeUnit.SECONDS), "释放读锁后轮换应完成");
    caller.join(5000);
    rotator.join(5000);
    assertEquals(2, service.versions("tool-lock").size(), "轮换应产生新版本并保留历史");
    assertThrows(RuntimeException.class, () -> service.headers("tool-lock", 1));
    assertEquals("sk-new", service.headers("tool-lock", 2).get("X-Api-Key"));
  }
}
