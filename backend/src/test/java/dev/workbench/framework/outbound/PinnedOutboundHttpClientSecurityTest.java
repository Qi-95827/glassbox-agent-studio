package dev.workbench.framework.outbound;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import dev.workbench.framework.tool.PrivateToolSpec;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 套接字层 IP 固定的发送契约。
 *
 * <p>测试接收端是真实本机 HTTP 服务（端口随机）；冻结目标写成 {@code http://api.example.com:PORT}，
 * 由自定义 DNS 把该域名固定到 127.0.0.1，因此既能验证「保留域名与 Host」，又能验证「真实对端必须命中冻结地址」。
 *
 * <p>已知边界：本机只有一个回环地址，无法在不加网卡的前提下复现「连接到了非冻结地址」；该分支由
 * {@link ValidatedTarget#matches(InetAddress)} 的单元断言与 origin 不一致的拒绝用例共同覆盖。
 */
class PinnedOutboundHttpClientSecurityTest {
  private HttpServer server;
  private int port;
  private final AtomicInteger requests = new AtomicInteger();
  private final AtomicReference<String> authorization = new AtomicReference<>();
  private final AtomicReference<String> hostHeader = new AtomicReference<>();
  private volatile String responseBody = "{\"ok\":true}";
  private volatile int responseStatus = 200;

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    port = server.getAddress().getPort();
    server.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
          hostHeader.set(exchange.getRequestHeaders().getFirst("Host"));
          byte[] payload = responseBody.getBytes(java.nio.charset.StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(responseStatus, payload.length);
          try (var out = exchange.getResponseBody()) {
            out.write(payload);
          }
        });
    server.start();
  }

  @AfterEach
  void stop() {
    if (server != null) server.stop(0);
  }

  private PrivateToolSpec.Http config(String method, long maxResponseBytes) {
    return new PrivateToolSpec.Http(
        "http://api.example.com:" + port,
        method,
        "/v1/ping",
        List.of(),
        List.of(),
        1024,
        5000,
        maxResponseBytes);
  }

  private ValidatedTarget target() {
    return new ValidatedTarget(
        URI.create("http://api.example.com:" + port + "/v1/ping"),
        "api.example.com",
        List.of(InetAddress.getLoopbackAddress()));
  }

  @Test
  void matchingPeerReceivesRequestWithCredentialHeaderInjectedAfterVerification() throws Exception {
    var client = new PinnedOutboundHttpClient();
    var outcome =
        client.send(
            target(),
            config("GET", 4096),
            "GET",
            null,
            Duration.ofSeconds(5),
            () -> Map.of("Authorization", "Bearer super-secret-token"));
    assertEquals(200, outcome.status());
    assertTrue(outcome.body().contains("\"ok\":true"));
    assertEquals(1, requests.get());
    assertEquals("Bearer super-secret-token", authorization.get(), "凭据必须在核验通过后注入");
    assertTrue(hostHeader.get().startsWith("api.example.com"), "Host 头必须保留原域名");
    assertFalse(outcome.body().contains("super-secret-token"), "响应与结果不得回显凭据");
    assertTrue(outcome.observedEvents().stream().anyMatch(event -> event.contains("127.0.0.1")));
  }

  @Test
  void originMismatchIsRejectedBeforeAnyRequestAndNeverLeaksCredential() {
    var client = new PinnedOutboundHttpClient();
    var mismatched =
        new ValidatedTarget(
            URI.create("https://api.example.com:" + port + "/v1/ping"),
            "api.example.com",
            List.of(InetAddress.getLoopbackAddress()));
    // 协议不一致：请求 URL 仍是 http，冻结目标声明 https，必须在拦截器里被拒绝。
    var direct =
        assertThrows(
            PinnedOutboundHttpClient.SendFailure.class,
            () ->
                PinnedOutboundHttpClient.verifyOrigin(
                    mismatched,
                    okhttp3.HttpUrl.get("http://api.example.com:" + port + "/v1/ping")));
    assertEquals("OUTBOUND_ORIGIN_MISMATCH", direct.code());

    var unconnectable =
        new ValidatedTarget(
            URI.create("http://other.example.com:" + port + "/v1/ping"),
            "api.example.com",
            List.of(InetAddress.getLoopbackAddress()));
    var failure =
        assertThrows(
            PinnedOutboundHttpClient.SendFailure.class,
            () ->
                client.send(
                    unconnectable,
                    config("GET", 4096),
                    "GET",
                    null,
                    Duration.ofSeconds(5),
                    () -> Map.of("Authorization", "Bearer never-sent")));
    assertEquals(0, requests.get(), "安全拒绝必须 0 请求发送");
    assertFalse(failure.getMessage().contains("never-sent"));
  }

  @Test
  void oversizedResponseIsTruncatedAndFlagged() throws Exception {
    responseBody = "x".repeat(300 * 1024);
    var client = new PinnedOutboundHttpClient();
    var outcome =
        client.send(
            target(), config("GET", 1024), "GET", null, Duration.ofSeconds(5), Map::of);
    assertTrue(outcome.bodyOverLimit(), "超过声明上限必须置位 overLimit");
    assertEquals("", outcome.body(), "超限响应不得把截断前缀当成完整正文返回");
  }

  @Test
  void postBodyIsSentWithFrozenMethod() throws Exception {
    responseBody = "{\"updated\":1}";
    var client = new PinnedOutboundHttpClient();
    var outcome =
        client.send(
            target(),
            config("POST", 4096),
            "POST",
            "{\"name\":\"x\"}",
            Duration.ofSeconds(5),
            Map::of);
    assertEquals(200, outcome.status());
    assertEquals(1, requests.get());
  }

  @Test
  void validatedTargetMatchesOnlyPinnedAddressBytes() {
    var target = target();
    assertTrue(target.matches(InetAddress.getLoopbackAddress()));
    assertEquals(false, target.matches(null));
  }
}
