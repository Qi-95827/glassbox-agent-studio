package dev.workbench.infrastructure.agentscope;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.framework.tool.PrivateToolSpec;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 携密 HTTP 的两处强制与服务端响应擦除。 */
class HttpPrivateToolCredentialGuardTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  private static String config(String origin) {
    return "{\"origin\":\""
        + origin
        + "\",\"method\":\"GET\",\"pathTemplate\":\"/v1/x\",\"allowedQueryKeys\":[],"
        + "\"allowedPathPatterns\":[],\"maxBytes\":1024,\"timeoutMs\":5000,"
        + "\"maxResponseBytes\":4096}";
  }

  private static PrivateToolSpec spec(String origin, Integer secretVersion) {
    return PrivateToolSpec.parse(
        JSON,
        "tool-1",
        "携密工具",
        "读取上游",
        "HTTP",
        PrivateToolSpec.PROTOCOL_V2,
        "LOW",
        "[]",
        config(origin),
        secretVersion);
  }

  @Test
  void credentialedHttpConfigMustBeHttps() {
    assertThrows(IllegalArgumentException.class, () -> spec("http://api.example.com", 1));
    spec("https://api.example.com", 1);
    // 无凭据的历史形态仍允许明文（发不出任何秘密）。
    spec("http://api.example.com", null);
  }

  @Test
  void adapterRejectsCredentialedPlaintextBeforeSending() {
    var plaintext = spec("http://api.example.com", null);
    assertThrows(
        IllegalStateException.class,
        () ->
            HttpPrivateToolAdapter.requireHttpsForCredentials(
                plaintext, Map.of("Authorization", "Bearer sk-live")));
    var secure = spec("https://api.example.com", 1);
    HttpPrivateToolAdapter.requireHttpsForCredentials(
        secure, Map.of("Authorization", "Bearer sk-live"));
    HttpPrivateToolAdapter.requireHttpsForCredentials(plaintext, Map.of());
  }

  @Test
  void echoedCredentialsAreRedactedInRawBase64AndUrlEncodedForms() {
    String token = "sk-live-abcdef123456";
    String body =
        "{\"echo\":{\"Authorization\":\"Bearer "
            + token
            + "\",\"raw\":\""
            + token
            + "\",\"b64\":\""
            + java.util.Base64.getEncoder()
                .encodeToString(token.getBytes(java.nio.charset.StandardCharsets.UTF_8))
            + "\",\"url\":\""
            + java.net.URLEncoder.encode(token, java.nio.charset.StandardCharsets.UTF_8)
            + "\"}}";
    String redacted =
        HttpPrivateToolAdapter.redactCredentials(body, Map.of("Authorization", "Bearer " + token));
    assertFalse(redacted.contains(token), "原始凭据不得出现：" + redacted);
    assertFalse(redacted.contains("sk-live"), "Bearer 值不得出现");
    assertFalse(
        redacted.contains(
            java.util.Base64.getEncoder()
                .encodeToString(token.getBytes(java.nio.charset.StandardCharsets.UTF_8))),
        "Base64 变体不得出现");
    assertEquals(body, HttpPrivateToolAdapter.redactCredentials(body, Map.of()));
  }
}
