package dev.workbench.framework.outbound;

import java.io.IOException;
import java.io.InputStream;

/**
 * 有界响应体读取器。
 *
 * <p>只按<b>实际读取字节</b>限流，不信任 {@code Content-Length}；探测到超限立刻停止读取并标记
 * {@code overLimit}，由调用方关闭响应并取消调用。上限统一收敛到 256 KB。
 */
public final class BoundedHttpBodyReader {
  /** 读取结果；{@code overLimit} 为真时 {@code bytes} 只是被截断的前缀，绝不能当成完整响应。 */
  public record Body(byte[] bytes, boolean overLimit, long declaredLength) {
    public String utf8() {
      return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }
  }

  private BoundedHttpBodyReader() {}

  /** 读取最多 {@code maxBytes} 字节；超出时返回截断前缀并置位 overLimit。 */
  public static Body read(InputStream in, long maxBytes) throws IOException {
    if (in == null) throw new IllegalArgumentException("响应流不能为空。");
    long limit = Math.max(1, Math.min(maxBytes, dev.workbench.framework.tool.PrivateToolSpec.MAX_RESPONSE_BYTES));
    var buffer = new java.io.ByteArrayOutputStream();
    byte[] chunk = new byte[8192];
    long total = 0;
    while (true) {
      long remaining = limit - total;
      // 多读 1 字节即可判定超限，不需要读完剩余内容。
      int request = (int) Math.min(chunk.length, remaining + 1);
      int read = in.read(chunk, 0, request);
      if (read < 0) break;
      total += read;
      if (total > limit) {
        int keep = (int) Math.max(0, limit - (total - read));
        if (keep > 0) buffer.write(chunk, 0, keep);
        return new Body(buffer.toByteArray(), true, total);
      }
      buffer.write(chunk, 0, read);
    }
    return new Body(buffer.toByteArray(), false, total);
  }
}
