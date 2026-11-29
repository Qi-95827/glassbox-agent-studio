package dev.workbench.framework.outbound;

/** 正例夹具：出站包内允许通过 OkHttpClient.newBuilder() 派生受控客户端。 */
public final class OutboundNewBuilderFixture {
  private OutboundNewBuilderFixture() {}

  public static okhttp3.OkHttpClient build() {
    return new okhttp3.OkHttpClient().newBuilder().build();
  }
}
