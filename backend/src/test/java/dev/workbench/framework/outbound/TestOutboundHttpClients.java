package dev.workbench.framework.outbound;

import java.time.Duration;
import javax.net.ssl.SSLContext;
import javax.net.ssl.X509TrustManager;
import okhttp3.OkHttpClient;

/**
 * 测试专用受控客户端入口：只在 {@code dev.workbench.framework.outbound} 包内构造自定义信任库的 OkHttpClient。
 *
 * <p>生产路径仍使用 {@link PinnedOutboundHttpClient#PinnedOutboundHttpClient()} 的系统信任库；
 * 该入口让 HTTPS 回显测试无需在生产类上开洞，也不破坏 ArchUnit「禁止业务代码自建客户端」规则。
 */
public final class TestOutboundHttpClients {
  private TestOutboundHttpClients() {}

  public static PinnedOutboundHttpClient trusting(
      SSLContext sslContext, X509TrustManager trustManager) {
    if (sslContext == null || trustManager == null)
      throw new IllegalArgumentException("测试信任库不能为空。");
    var base =
        new OkHttpClient.Builder()
            .proxy(java.net.Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(Duration.ofSeconds(10))
            .readTimeout(Duration.ofSeconds(10))
            .sslSocketFactory(sslContext.getSocketFactory(), trustManager)
            .build();
    return new PinnedOutboundHttpClient(base);
  }
}
