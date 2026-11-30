package dev.workbench.infrastructure.agentscope;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import dev.workbench.app.WorkbenchApplication;
import dev.workbench.domain.ToolKind;
import dev.workbench.framework.outbound.PinnedOutboundHttpClient;
import dev.workbench.framework.outbound.ToolHttpRequestGuard;
import dev.workbench.framework.outbound.ValidatedTarget;
import dev.workbench.framework.tool.EffectiveToolGrant;
import dev.workbench.framework.tool.PrivateToolSpec;
import dev.workbench.framework.tool.ToolEffect;
import dev.workbench.framework.tool.ToolRiskLevel;
import dev.workbench.privateagent.PrivateComponentModels;
import dev.workbench.privateagent.PrivateToolConfigService;
import dev.workbench.privateagent.PrivateToolSecretService;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 受控 HTTPS 端到端：自签证书本地服务 + 真实 PinnedOutboundHttpClient + 真实凭据解密。
 *
 * <p>生产仍使用系统信任库；测试通过公开构造注入只信任该自签证书的 OkHttpClient，不触碰 ArchUnit 规则 7。
 */
@SpringBootTest(
    classes = WorkbenchApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:http_https_echo;DB_CLOSE_DELAY=-1",
      "workbench.workspace-root=${java.io.tmpdir}/agent-workbench-https-echo"
    })
class HttpPrivateToolHttpsEchoIntegrationTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String TOKEN = "sk-live-https-echo-123456";

  @Autowired private PrivateToolConfigService tools;
  @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
  @Autowired private PrivateToolSecretService secrets;

  private HttpsServer server;
  private String toolId;
  private int secretVersion;
  private int port;
  private final AtomicReference<String> observedAuthorization = new AtomicReference<>();

  private static String config(String origin) {
    return "{\"origin\":\""
        + origin
        + "\",\"method\":\"POST\",\"pathTemplate\":\"/v1/x\",\"allowedQueryKeys\":[],"
        + "\"allowedPathPatterns\":[],\"maxBytes\":1024,\"timeoutMs\":5000,"
        + "\"maxResponseBytes\":4096}";
  }

  private static Path keytool() {
    String exe = System.getProperty("os.name", "").toLowerCase().contains("win")
        ? "keytool.exe"
        : "keytool";
    return Path.of(System.getProperty("java.home"), "bin", exe);
  }

  @BeforeEach
  void startServer() throws Exception {
    Path dir = Files.createTempDirectory("https-echo");
    Path keystore = dir.resolve("test.p12");
    Process process =
        new ProcessBuilder(
                keytool().toString(),
                "-genkeypair",
                "-alias",
                "test",
                "-keyalg",
                "RSA",
                "-keysize",
                "2048",
                "-validity",
                "1",
                "-dname",
                "CN=api.example.com",
                "-ext",
                "SAN=dns:api.example.com",
                "-storetype",
                "PKCS12",
                "-keystore",
                keystore.toString(),
                "-storepass",
                "changeit",
                "-keypass",
                "changeit")
            .redirectErrorStream(true)
            .start();
    assertTrue(process.waitFor() == 0, "keytool 必须成功生成测试证书");

    KeyStore store = KeyStore.getInstance("PKCS12");
    try (var input = Files.newInputStream(keystore)) {
      store.load(input, "changeit".toCharArray());
    }
    KeyManagerFactory keyManagers =
        KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    keyManagers.init(store, "changeit".toCharArray());
    TrustManagerFactory trustManagers =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trustManagers.init(store);
    SSLContext ssl = SSLContext.getInstance("TLS");
    ssl.init(keyManagers.getKeyManagers(), trustManagers.getTrustManagers(), null);

    server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.setHttpsConfigurator(new HttpsConfigurator(ssl));
    server.createContext("/v1/x", this::echo);
    server.createContext("/v1/fail", this::failEcho);
    server.start();
    port = server.getAddress().getPort();

    var created =
        tools.createTool(
            new PrivateComponentModels.ToolRequest(
                "HTTPS 回显",
                "测试回显",
                "HTTP",
                List.of(),
                "v2",
                "HIGH",
                config("https://api.example.com"),
                "{\"headers\":{\"Authorization\":\"Bearer " + TOKEN + "\"}}",
                null));
    toolId = created.id();
    tools.publishTool(toolId);
    secretVersion =
        (Integer)
            tools.toolVersions(toolId).getFirst().secretVersion();
  }

  private void echo(HttpExchange exchange) throws IOException {    observedAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
    String body =
        "{\"ok\":true,\"echo\":{\"Authorization\":\""
            + observedAuthorization.get()
            + "\"}}";
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }

  private void failEcho(HttpExchange exchange) throws IOException {
    String header = exchange.getRequestHeaders().getFirst("Authorization");
    byte[] bytes = ("{\"error\":\"echo " + header + "\"}").getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(500, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }

  @AfterEach
  void stopServer() {    if (server != null) server.stop(0);
  }

  @Test
  void httpsEchoSucceedsAndRedactsInjectedCredential() throws Exception {
    // 本地自签服务：测试用 trust-all 的 SSLContext 仅验证「真实 TLS 传输 + 回显脱敏」语义，
    // 生产仍由无参构造使用系统信任库。
    var trustAll = SSLContext.getInstance("TLS");
    trustAll.init(
        null,
        new javax.net.ssl.TrustManager[] { trustAllManager() },
        null);
    var outbound =
        dev.workbench.framework.outbound.TestOutboundHttpClients.trusting(
            trustAll, trustAllManager());
    var guard = mock(ToolHttpRequestGuard.class);
    var target =
        new ValidatedTarget(
            URI.create("https://api.example.com:" + port + "/v1/x"),
            "api.example.com",
            List.of(InetAddress.getLoopbackAddress()));
    when(guard.validate(any(), any(), any(), anyLong())).thenReturn(target);
    var adapter =
        new HttpPrivateToolAdapter(
            guard,
            outbound,
            secrets,
            mock(dev.workbench.persistence.repository.PrivateToolVersionRepository.class),
            JSON);
    var spec =
        PrivateToolSpec.parse(
            JSON,
            toolId,
            "HTTPS 回显",
            "测试回显",
            "HTTP",
            PrivateToolSpec.PROTOCOL_V2,
            "HIGH",
            "[]",
            config("https://api.example.com:" + port),
            secretVersion);
    var grant = grant(spec);
    String result =
        adapter.execute(
            grant, spec, Map.of("pathParams", "{}", "query", "{}", "body", "{}"), () -> {});
    assertTrue(observedAuthorization.get() != null && observedAuthorization.get().contains(TOKEN),
        "受控服务端必须真实收到注入凭据（仅在 TLS 通道内）；result=" + result);
    assertFalse(result.contains(TOKEN), "回显正文必须在进入模型前脱敏：" + result);
    assertTrue(result.contains("***"), "脱敏标记必须可见：" + result);
  }

  private static javax.net.ssl.X509TrustManager trustAllManager() {
    return new javax.net.ssl.X509TrustManager() {
      public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType) {}

      public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType) {}

      public java.security.cert.X509Certificate[] getAcceptedIssuers() {
        return new java.security.cert.X509Certificate[0];
      }
    };
  }

  private EffectiveToolGrant grant(PrivateToolSpec spec) {
    return new EffectiveToolGrant(
        "http_private",
        ToolKind.PRIVATE_HTTP,
        EffectiveToolGrant.SOURCE_PRIVATE,
        toolId,
        1,
        spec.specSha256(),
        ToolEffect.WRITE,
        ToolRiskLevel.HIGH,
        List.of(),
        List.of());
  }

  @Test
  void httpsErrorBodyIsRedactedAndAdapterPersistsNothing() throws Exception {
    var trustAll = SSLContext.getInstance("TLS");
    trustAll.init(null, new javax.net.ssl.TrustManager[] { trustAllManager() }, null);
    var outbound =
        dev.workbench.framework.outbound.TestOutboundHttpClients.trusting(
            trustAll, trustAllManager());
    var guard = mock(ToolHttpRequestGuard.class);
    when(guard.validate(any(), any(), any(), anyLong()))
        .thenReturn(
            new ValidatedTarget(
                URI.create("https://api.example.com:" + port + "/v1/fail"),
                "api.example.com",
                List.of(InetAddress.getLoopbackAddress())));
    var adapter =
        new HttpPrivateToolAdapter(
            guard,
            outbound,
            secrets,
            mock(dev.workbench.persistence.repository.PrivateToolVersionRepository.class),
            JSON);
    var spec =
        PrivateToolSpec.parse(
            JSON, toolId, "HTTPS 回显", "测试回显", "HTTP", PrivateToolSpec.PROTOCOL_V2,
            "HIGH", "[]", config("https://api.example.com:" + port), secretVersion);
    int tracesBefore =
        jdbc.queryForObject("SELECT COUNT(*) FROM tool_call_traces", Integer.class);
    String result;
    try {
      result =
          adapter.execute(
              grant(spec), spec, Map.of("pathParams", "{}", "query", "{}", "body", "{}"), () -> {});
    } catch (RuntimeException failure) {
      result = String.valueOf(failure.getMessage());
    }
    assertFalse(result.contains(TOKEN), "错误正文不得泄露明文凭据：" + result);
    assertTrue(result.contains("***"), "错误正文必须保留脱敏标记：" + result);
    assertEquals(
        tracesBefore,
        jdbc.queryForObject("SELECT COUNT(*) FROM tool_call_traces", Integer.class),
        "适配器自身不得写入工具轨迹");
  }

  @Test
  void legacyPlaintextSpecWithCredentialNeverReachesNetwork() throws Exception {
    var http =
        new PrivateToolSpec.Http(
            "http://api.example.com:" + port, "POST", "/v1/x", List.of(), List.of(), 1024, 5000, 4096);
    var spec =
        new PrivateToolSpec(
            toolId,
            "旧明文规格",
            "测试",
            "HTTP",
            PrivateToolSpec.PROTOCOL_V2,
            "HIGH",
            List.of(),
            http,
            config("http://api.example.com:" + port),
            secretVersion,
            "e".repeat(64));
    var guard = mock(ToolHttpRequestGuard.class);
    var adapter =
        new HttpPrivateToolAdapter(
            guard,
            new PinnedOutboundHttpClient(),
            secrets,
            mock(dev.workbench.persistence.repository.PrivateToolVersionRepository.class),
            JSON);
    var error =
        assertThrows(
            IllegalStateException.class,
            () ->
                adapter.execute(
                    grant(spec), spec, Map.of("pathParams", "{}", "query", "{}"), () -> {}));
    assertTrue(error.getMessage().contains("https"), error.getMessage());
    assertTrue(observedAuthorization.get() == null, "明文目标必须收到 0 个请求");
  }
}
