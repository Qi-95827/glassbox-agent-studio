package dev.workbench.framework.outbound;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.framework.tool.PrivateToolSpec;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * L2 受控 HTTP 的请求装配与 DNS 校验。
 *
 * <p>重点断言：禁回环不可绕过、查询键必须白名单、路径参数逐段编码、每次调用只解析一次、超时按截止时间结束。
 */
class ToolHttpRequestGuardTest {
  private final ObjectMapper json = new ObjectMapper();

  private PrivateToolSpec spec(String path, List<String> queryKeys, long timeoutMs) {
    String config =
        "{\"origin\":\"https://api.example.com\",\"method\":\"GET\",\"pathTemplate\":\""
            + path
            + "\",\"allowedQueryKeys\":["
            + String.join(",", queryKeys.stream().map(key -> "\"" + key + "\"").toList())
            + "],\"allowedPathPatterns\":[],\"maxBytes\":1024,\"timeoutMs\":"
            + timeoutMs
            + ",\"maxResponseBytes\":4096}";
    return PrivateToolSpec.parse(
        json,
        "tool-1",
        "示例",
        "示例",
        "HTTP",
        PrivateToolSpec.PROTOCOL_V2,
        "LOW",
        "[]",
        config,
        1);
  }

  private static InetAddress address(String literal) {
    try {
      return InetAddress.getByName(literal);
    } catch (UnknownHostException e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void loopbackAndPrivateAddressesAreAlwaysRejected() {
    var guard = new ToolHttpRequestGuard(host -> new InetAddress[] {address("127.0.0.1")});
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    var rejected =
        assertThrows(
            ToolHttpRequestGuard.Rejected.class,
            () -> guard.validate(spec("/v1/x", List.of(), 5000), Map.of(), Map.of(), deadline));
    assertEquals("HTTP_LOOPBACK_FORBIDDEN", rejected.code());

    var privateGuard =
        new ToolHttpRequestGuard(host -> new InetAddress[] {address("10.1.2.3")});
    var privateRejected =
        assertThrows(
            ToolHttpRequestGuard.Rejected.class,
            () ->
                privateGuard.validate(
                    spec("/v1/x", List.of(), 5000), Map.of(), Map.of(), deadline));
    assertEquals("HTTP_PRIVATE_FORBIDDEN", privateRejected.code());
  }

  @Test
  void resolvesExactlyOncePerCall() {
    AtomicInteger calls = new AtomicInteger();
    var guard =
        new ToolHttpRequestGuard(
            host -> {
              calls.incrementAndGet();
              return new InetAddress[] {address("93.184.216.34")};
            });
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    var target = guard.validate(spec("/v1/x", List.of(), 5000), Map.of(), Map.of(), deadline);
    assertEquals(1, calls.get());
    assertTrue(target.matches(address("93.184.216.34")));
    assertEquals("api.example.com", target.host());
    assertTrue(target.uri().toString().startsWith("https://api.example.com/v1/x"));
    assertEquals(1, calls.get(), "校验过程不得二次解析");
  }

  @Test
  void queryKeysMustBeWhitelistedAndAreSorted() {
    var guard =
        new ToolHttpRequestGuard(host -> new InetAddress[] {address("93.184.216.34")});
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    var rejected =
        assertThrows(
            ToolHttpRequestGuard.Rejected.class,
            () ->
                guard.validate(
                    spec("/v1/x", List.of("q"), 5000),
                    Map.of(),
                    Map.of("other", "1"),
                    deadline));
    assertEquals("HTTP_QUERY_KEY_FORBIDDEN", rejected.code());

    var target =
        guard.validate(
            spec("/v1/x", List.of("b", "a"), 5000),
            Map.of(),
            new java.util.LinkedHashMap<>(Map.of("b", "2", "a", "1")),
            deadline);
    assertTrue(target.uri().getRawQuery().startsWith("a=1"), "查询参数必须按键稳定排序");
  }

  @Test
  void pathParametersAreSubstitutedAndCannotEscape() {
    var guard =
        new ToolHttpRequestGuard(host -> new InetAddress[] {address("93.184.216.34")});
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    var target =
        guard.validate(
            spec("/v1/items/{id}", List.of(), 5000), Map.of("id", "a b"), Map.of(), deadline);
    assertTrue(target.uri().getRawPath().endsWith("/v1/items/a%20b"), "路径参数必须逐段编码一次");

    var missing =
        assertThrows(
            ToolHttpRequestGuard.Rejected.class,
            () ->
                guard.validate(
                    spec("/v1/items/{id}", List.of(), 5000), Map.of(), Map.of(), deadline));
    assertEquals("HTTP_PATH_PARAM_MISSING", missing.code());

    var escape =
        assertThrows(
            ToolHttpRequestGuard.Rejected.class,
            () ->
                guard.validate(
                    spec("/v1/items/{id}", List.of(), 5000),
                    Map.of("id", "../admin"),
                    Map.of(),
                    deadline));
    assertEquals("HTTP_PATH_PARAM_INVALID", escape.code());
  }

  @Test
  void slowResolverFailsAtDeadlineAndLateResultCannotSend() throws Exception {
    var release = new java.util.concurrent.CountDownLatch(1);
    var guard =
        new ToolHttpRequestGuard(
            host -> {
              try {
                release.await(2, java.util.concurrent.TimeUnit.SECONDS);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return new InetAddress[] {address("93.184.216.34")};
            });
    long deadline = System.nanoTime() + Duration.ofMillis(150).toNanos();
    long started = System.nanoTime();
    var rejected =
        assertThrows(
            ToolHttpRequestGuard.Rejected.class,
            () -> guard.validate(spec("/v1/x", List.of(), 5000), Map.of(), Map.of(), deadline));
    long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();
    assertEquals("HTTP_RESOLVER_TIMEOUT", rejected.code());
    assertTrue(elapsedMillis < 1500, "必须在截止时间附近结束，而不是等解析返回");
    release.countDown();
  }

  @Test
  void saturatedResolverPoolFailsFast() {
    var pool = Executors.newSingleThreadExecutor();
    pool.shutdownNow();
    var guard =
        new ToolHttpRequestGuard(
            host -> new InetAddress[] {address("93.184.216.34")}, pool);
    long deadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
    var rejected =
        assertThrows(
            ToolHttpRequestGuard.Rejected.class,
            () -> guard.validate(spec("/v1/x", List.of(), 5000), Map.of(), Map.of(), deadline),
            "线程池不可用时必须立即失败，不能阻塞排队");
    assertEquals("HTTP_RESOLVER_BUSY", rejected.code());
    guard.close();
  }
}
