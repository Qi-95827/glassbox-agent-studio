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
import dev.workbench.persistence.repository.PrivateToolVersionRepository;
import dev.workbench.privateagent.PrivateToolSecretService;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.junit.jupiter.api.Test;

/** 对端核验失败时必须在解密凭据之前终止，且不得触发任何解密调用。 */
class HttpPrivateToolLazyCredentialTest {
  private static final String CONFIG =
      "{\"origin\":\"https://api.example.com\",\"method\":\"GET\",\"pathTemplate\":\"/v1/x\","
          + "\"allowedQueryKeys\":[],\"allowedPathPatterns\":[],\"maxBytes\":1024,"
          + "\"timeoutMs\":5000,\"maxResponseBytes\":4096}";

  @Test
  void peerMismatchNeverDecryptsCredential() throws Exception {
    var guard = mock(ToolHttpRequestGuard.class);
    var client = mock(PinnedOutboundHttpClient.class);
    var secrets = mock(PrivateToolSecretService.class);
    var versions = mock(PrivateToolVersionRepository.class);
    var target = mock(ValidatedTarget.class);
    when(guard.validate(any(), any(), any(), anyLong())).thenReturn(target);
    when(secrets.lockFor("tool-1")).thenReturn(new ReentrantReadWriteLock());
    when(secrets.headers(any(), any())).thenReturn(Map.of("Authorization", "Bearer sk-secret"));
    when(client.send(any(), any(), any(), any(), any(), any()))
        .thenThrow(
            new PinnedOutboundHttpClient.SendFailure(
                "OUTBOUND_PEER_MISMATCH", "实际连接对端与冻结地址不一致，请求未发送。"));
    var adapter =
        new HttpPrivateToolAdapter(guard, client, secrets, versions, new ObjectMapper());
    var spec =
        PrivateToolSpec.parse(
            new ObjectMapper(),
            "tool-1",
            "惰性凭据",
            "测试惰性解密",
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
    var failure =
        assertThrows(
            IllegalStateException.class,
            () ->
                adapter.execute(
                    grant, spec, Map.of("pathParams", "{}", "query", "{}"), () -> {}));
    assertTrue(
        failure.getMessage().contains("对端"),
        "必须保留对端不一致的明确原因：" + failure.getMessage());
    verify(secrets, never()).headers(any(), any());
  }

  @Test
  void originMismatchNeverDecryptsCredential() throws Exception {
    var guard = mock(ToolHttpRequestGuard.class);
    var client = mock(PinnedOutboundHttpClient.class);
    var secrets = mock(PrivateToolSecretService.class);
    var versions = mock(PrivateToolVersionRepository.class);
    var target = mock(ValidatedTarget.class);
    when(guard.validate(any(), any(), any(), anyLong())).thenReturn(target);
    when(secrets.lockFor("tool-1")).thenReturn(new ReentrantReadWriteLock());
    when(secrets.headers(any(), any())).thenReturn(Map.of("Authorization", "Bearer sk-secret"));
    when(client.send(any(), any(), any(), any(), any(), any()))
        .thenThrow(
            new PinnedOutboundHttpClient.SendFailure(
                "OUTBOUND_ORIGIN_MISMATCH", "请求 origin 与冻结配置不一致，请求未发送。"));
    var adapter =
        new HttpPrivateToolAdapter(guard, client, secrets, versions, new ObjectMapper());
    var spec =
        PrivateToolSpec.parse(
            new ObjectMapper(),
            "tool-1",
            "惰性凭据",
            "测试惰性解密",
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
    var failure =
        assertThrows(
            IllegalStateException.class,
            () ->
                adapter.execute(
                    grant, spec, Map.of("pathParams", "{}", "query", "{}"), () -> {}));
    assertTrue(
        failure.getMessage().contains("origin"),
        "必须保留 origin 不一致的明确原因：" + failure.getMessage());
    verify(secrets, never()).headers(any(), any());
  }
}
