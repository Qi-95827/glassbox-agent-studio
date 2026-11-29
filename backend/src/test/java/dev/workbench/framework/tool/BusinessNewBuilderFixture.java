package dev.workbench.framework.tool;

/** 反例夹具：出站包之外自建客户端应被 ArchUnit 规则 7 拒绝。 */
public final class BusinessNewBuilderFixture {
  private BusinessNewBuilderFixture() {}

  public static okhttp3.OkHttpClient build() {
    return new okhttp3.OkHttpClient().newBuilder().build();
  }
}
