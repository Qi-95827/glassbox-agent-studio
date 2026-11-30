package dev.workbench.framework.outbound;

import dev.workbench.framework.tool.PrivateToolSpec;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import okhttp3.Connection;
import okhttp3.Dns;
import okhttp3.EventListener;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * 套接字层固定对端的受控 HTTP 客户端。
 *
 * <p>发送契约（顺序即安全边界）：
 *
 * <ol>
 *   <li>调用方已用 {@link ToolHttpRequestGuard} 在总截止时间内完成一次解析，得到 {@link ValidatedTarget}；
 *   <li>本类只把已校验地址交给自定义 {@link Dns}，因此连接阶段不可能解析出别的地址；
 *   <li>{@code Proxy.NO_PROXY}、禁重定向、禁跨协议重定向；请求 URL 保留原域名，Host/SNI/证书校验不变；
 *   <li>最后一个网络拦截器在<b>每次真实网络交换</b>（新连接与池内复用连接）核对请求 origin 与
 *       {@code chain.connection().socket().inetAddress}；不通过直接抛 {@link IOException}，绝不调用
 *       {@code chain.proceed}，也绝不解密凭据；
 *   <li>全部通过后才调用凭据供应器解密并注入 Header，明文只存在于本次请求对象内，不落库、不进日志。
 * </ol>
 *
 * <p>已知边界：本类不重试任何请求（含幂等请求）；安全拒绝一律无副作用失败。
 */
@org.springframework.stereotype.Component
public final class PinnedOutboundHttpClient {
  private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
  private static final MediaType TEXT = MediaType.get("text/plain; charset=utf-8");

  private final OkHttpClient base;

  public PinnedOutboundHttpClient() {
    this(
        new OkHttpClient.Builder()
            .proxy(java.net.Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(Duration.ofSeconds(10))
            .readTimeout(Duration.ofSeconds(10))
            .build());
  }

  public PinnedOutboundHttpClient(OkHttpClient base) {
    this.base = base;
  }

  /** 一次发送的结果；{@code peerAddress} 是加密通道建立后真实对端，用于测试与审计。 */
  public record Outcome(
      int status,
      String body,
      boolean bodyOverLimit,
      Map<String, String> responseHeaders,
      String peerAddress,
      List<String> observedEvents) {}

  /** 发送失败：安全拒绝、超时、超限或网络异常统一收敛，错误消息永不含凭据。 */
  public static final class SendFailure extends IOException {
    private final String code;

    public SendFailure(String code, String message) {
      super(message);
      this.code = code;
    }

    public String code() {
      return code;
    }
  }

  /**
   * 发送一次请求。
   *
   * @param credentials 解密后的请求头；只在网络拦截器核验通过后被调用一次
   * @param remaining 剩余预算，作为 {@code callTimeout}，覆盖排队、TLS、等锁与响应读完
   */
  public Outcome send(
      ValidatedTarget target,
      PrivateToolSpec.Http config,
      String method,
      String bodyText,
      Duration remaining,
      Supplier<Map<String, String>> credentials)
      throws IOException {
    if (target == null || config == null) throw new IllegalArgumentException("出站目标或配置为空。");
    long millis = Math.max(1, remaining.toMillis());
    List<String> events = Collections.synchronizedList(new ArrayList<>());
    java.util.concurrent.atomic.AtomicReference<String> peer =
        new java.util.concurrent.atomic.AtomicReference<>("");
    var verification =
        new Interceptor() {
          @Override
          public Response intercept(Chain chain) throws IOException {
            Request request = chain.request();
            verifyOrigin(target, request.url());
            Connection connection = chain.connection();
            if (connection == null)
              throw new SendFailure("OUTBOUND_CONNECTION_MISSING", "出站连接尚未建立，拒绝发送。");
            InetAddress remote = connection.socket().getInetAddress();
            if (!target.matches(remote))
              throw new SendFailure(
                  "OUTBOUND_PEER_MISMATCH",
                  "实际连接对端与冻结地址不一致，请求未发送（期望 " + target.describePinned() + "）。");
            peer.set(remote.getHostAddress());
            Map<String, String> headers = credentials == null ? Map.of() : credentials.get();
            Request.Builder builder = request.newBuilder();
            if (headers != null) headers.forEach(builder::header);
            return chain.proceed(builder.build());
          }
        };
    OkHttpClient client =
        base.newBuilder()
            .callTimeout(Duration.ofMillis(millis))
            .dns(new PinnedDns(target))
            .addNetworkInterceptor(verification)
            .eventListener(
                new EventListener() {
                  @Override
                  public void connectStart(
                      okhttp3.Call call, java.net.InetSocketAddress address, java.net.Proxy proxy) {
                    events.add("connectStart:" + address.getAddress().getHostAddress());
                  }

                  @Override
                  public void connectionAcquired(okhttp3.Call call, Connection connection) {
                    events.add(
                        "connectionAcquired:"
                            + connection.socket().getInetAddress().getHostAddress());
                  }
                })
            .build();
    Request request;
    try {
      request = buildRequest(target, method, config, bodyText);
    } catch (RuntimeException e) {
      throw new SendFailure("OUTBOUND_REQUEST_INVALID", "请求无法装配，未发送。");
    }
    long started = System.nanoTime();
    try (Response response = client.newCall(request).execute()) {
      long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();
      if (elapsedMillis > millis + 50)
        throw new SendFailure("OUTBOUND_TIMEOUT", "出站请求超出总时限，已终止。");
      long limit =
          Math.min(
              config.maxResponseBytes(), dev.workbench.framework.tool.PrivateToolSpec.MAX_RESPONSE_BYTES);
      var body = response.body();
      if (body == null) throw new SendFailure("OUTBOUND_EMPTY_BODY", "响应缺少正文。");
      var read = BoundedHttpBodyReader.read(body.byteStream(), limit);
      Map<String, String> headers = new LinkedHashMap<>();
      for (String name : response.headers().names())
        headers.put(name, String.join(", ", response.headers(name)));
      return new Outcome(
          response.code(),
          read.overLimit() ? "" : read.utf8(),
          read.overLimit(),
          Map.copyOf(headers),
          peer.get(),
          List.copyOf(events));
    } catch (SendFailure failure) {
      throw failure;
    } catch (java.io.InterruptedIOException timeout) {
      throw new SendFailure("OUTBOUND_TIMEOUT", "出站请求在总时限内未完成，已终止。");
    } catch (IOException failure) {
      // 底层异常消息可能包含请求 URL，但不含 Header；仍统一改写为稳定安全文案。
      throw new SendFailure("OUTBOUND_FAILED", "出站请求失败或被安全策略拒绝。");
    }
  }

  private static Request buildRequest(
      ValidatedTarget target, String method, PrivateToolSpec.Http config, String bodyText) {
    Request.Builder builder = new Request.Builder().url(target.uri().toString());
    String verb = method == null ? "" : method.strip().toUpperCase(java.util.Locale.ROOT);
    if ("GET".equals(verb)) {
      builder.get();
    } else {
      RequestBody body =
          RequestBody.create(
              bodyText == null ? "{}" : bodyText, JSON);
      builder.method(verb, body);
    }
    return builder.build();
  }

  /** 请求 origin 必须与冻结配置逐项一致：协议、主机（忽略大小写）、端口。 */
  static void verifyOrigin(ValidatedTarget target, okhttp3.HttpUrl url) throws SendFailure {
    URI expected = target.uri();
    int expectedPort = expected.getPort() < 0 ? defaultPort(expected.getScheme()) : expected.getPort();
    int actualPort = url.port();
    if (!expected.getScheme().equalsIgnoreCase(url.scheme())
        || !expected.getHost().equalsIgnoreCase(url.host())
        || expectedPort != actualPort)
      throw new SendFailure("OUTBOUND_ORIGIN_MISMATCH", "请求 origin 与冻结配置不一致，拒绝发送。");
  }

  private static int defaultPort(String scheme) {
    return "https".equalsIgnoreCase(scheme) ? 443 : 80;
  }

  /** 只为冻结 host 返回已校验地址；其他主机名一律解析失败，杜绝二次解析。 */
  private record PinnedDns(ValidatedTarget target) implements Dns {
    @Override
    public List<InetAddress> lookup(String hostname) throws java.net.UnknownHostException {
      if (hostname == null || !hostname.equalsIgnoreCase(target.host()))
        throw new java.net.UnknownHostException("未冻结的主机名不允许解析。");
      return target.pinnedAddresses();
    }
  }

  /** 仅测试使用：暴露基础客户端用于断言连接池复用。 */
  OkHttpClient baseClient() {
    return base;
  }

  static MediaType textMediaType() {
    return TEXT;
  }
}
