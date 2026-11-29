package dev.workbench.framework.tool;

import java.util.Map;
import java.util.concurrent.locks.ReadWriteLock;

/**
 * 携密工具凭据的只读端口。
 *
 * <p>framework 与 infrastructure 只依赖本端口，业务实现（私有工具凭据服务）反向实现它，避免
 * {@code infrastructure ↔ privateagent} 形成包循环。
 *
 * <p>契约：轮换持写锁并覆盖事务提交；发送持读锁从「校验有效性、解密」直到网络拦截器返回。实现方不得
 * 在锁外解密，也不得把明文写入任何持久化或日志。
 */
public interface PrivateToolCredentialPort {
  /** 按工具 ID 的读写锁；同一进程内必须返回同一把锁。 */
  ReadWriteLock lockFor(String toolId);

  /** 校验 {@code (toolId, secretVersion)} 存在且未撤销；失效时抛出带稳定原因码的异常。 */
  void requireLive(String toolId, Integer secretVersion);

  /** 解密请求头；只在已持读锁且已通过 {@link #requireLive} 后调用。 */
  Map<String, String> headers(String toolId, Integer secretVersion);
}
