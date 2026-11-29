package dev.workbench.framework.outbound;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;

/**
 * 已通过 DNS 预校验的出站目标。
 *
 * <p>{@code uri} 保留原域名（Host 与 TLS SNI 不变），{@code pinnedAddresses} 是本次唯一允许的对端地址集合。
 * 值对象不可变，迟到的解析结果无法再改写它。
 */
public record ValidatedTarget(URI uri, String host, List<InetAddress> pinnedAddresses) {
  public ValidatedTarget {
    if (uri == null || host == null || host.isBlank())
      throw new IllegalArgumentException("出站目标缺少地址。");
    pinnedAddresses = pinnedAddresses == null ? List.of() : List.copyOf(pinnedAddresses);
    if (pinnedAddresses.isEmpty()) throw new IllegalArgumentException("出站目标没有可固定的地址。");
  }

  /** 判断真实连接对端是否属于本次冻结地址；字节级比较，不做域名回退。 */
  public boolean matches(InetAddress address) {
    if (address == null) return false;
    for (InetAddress pinned : pinnedAddresses)
      if (java.util.Arrays.equals(pinned.getAddress(), address.getAddress())) return true;
    return false;
  }

  public String describePinned() {
    return pinnedAddresses.stream().map(InetAddress::getHostAddress).sorted().toList().toString();
  }
}
