package dev.workbench.privateagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.domain.WorkbenchTime;
import dev.workbench.framework.secret.SecretCipher;
import dev.workbench.persistence.entity.PrivateToolSecretVersionEntity;
import dev.workbench.persistence.repository.PrivateToolSecretVersionRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 携密工具的凭据版本管理。
 *
 * <p>并发契约：单机进程内按<b>工具 ID</b> 分配读写锁。轮换持写锁直到事务提交（用
 * {@link TransactionTemplate} 把提交包在锁内，而不是靠 {@code @Transactional} 在方法返回后才提交），
 * 发送持读锁从「校验有效性与解密」一直到网络拦截器 {@code proceed} 返回。网络调用期间不持数据库事务。
 *
 * <p>明文只在内存中出现，永远不落库、不进日志、不进轨迹与配方。
 */
@Service
public class PrivateToolSecretService implements dev.workbench.framework.tool.PrivateToolCredentialPort {
  private final PrivateToolSecretVersionRepository secrets;
  private final TransactionTemplate transactions;
  private final ObjectMapper json;
  private final SecretCipher cipher;
  private final Map<String, ReentrantReadWriteLock> locks = new ConcurrentHashMap<>();

  @org.springframework.beans.factory.annotation.Autowired
  public PrivateToolSecretService(
      PrivateToolSecretVersionRepository secrets,
      TransactionTemplate transactions,
      ObjectMapper json) {
    this(secrets, transactions, json, SecretCipher.shared());
  }

  public PrivateToolSecretService(
      PrivateToolSecretVersionRepository secrets,
      TransactionTemplate transactions,
      ObjectMapper json,
      SecretCipher cipher) {
    this.secrets = secrets;
    this.transactions = transactions;
    this.json = json;
    this.cipher = cipher;
  }

  /** 按工具 ID 的读写锁；轮换持写锁、发送持读锁，先取得许可的在途请求保留原结果。 */
  @Override
  public ReentrantReadWriteLock lockFor(String toolId) {
    return locks.computeIfAbsent(toolId, key -> new ReentrantReadWriteLock());
  }

  /** 轮换结果；{@code revokedVersions} 只含本次被撤销的版本号，不含任何密文。 */
  public record Rotation(int secretVersion, String maskedSummary, List<Integer> revokedVersions) {}

  /** 凭据版本不可用：已撤销、不存在或归属不符，一律拒绝解密与发送。 */
  public static final class CredentialVersionRevoked extends IllegalStateException {
    private final String code;

    CredentialVersionRevoked(String code, String message) {
      super(message);
      this.code = code;
    }

    public String code() {
      return code;
    }
  }

  /**
   * 轮换：撤销旧版本、写入新版本，并返回新版本号。
   *
   * <p>写锁覆盖整个事务（含提交）；因此提交完成后的发送一定看到撤销，而之前开始的发送仍使用旧凭据。
   */
  public Rotation rotate(String toolId, String secretJson, String maskedSummary) {
    if (toolId == null || toolId.isBlank()) throw new IllegalArgumentException("工具标识不能为空。");
    if (secretJson == null || secretJson.isBlank())
      throw new IllegalArgumentException("凭据内容不能为空。");
    var lock = lockFor(toolId).writeLock();
    lock.lock();
    try {
      Rotation rotation =
          transactions.execute(
              status -> rotateInTransaction(toolId, secretJson, maskedSummary));
      if (rotation == null) throw new IllegalStateException("凭据轮换事务未提交。");
      return rotation;
    } finally {
      lock.unlock();
    }
  }

  /**
   * 在调用方已开启的事务内完成轮换。
   *
   * <p>只有「轮换 + 发布引用新版本的工具版本」在同一事务里才允许直接调用；调用方必须已持有该工具的
   * 写锁，并在事务提交后才释放。
   */
  public Rotation rotateInTransaction(String toolId, String secretJson, String maskedSummary) {
    var live = secrets.findLiveByToolId(toolId);
    String now = WorkbenchTime.now();
    var revoked = new ArrayList<Integer>();
    for (var row : live) {
      row.revoke(now);
      secrets.save(row);
      revoked.add(row.getSecretVersion());
    }
    int next =
        secrets.findByToolIdOrderBySecretVersionDesc(toolId).stream()
                .mapToInt(PrivateToolSecretVersionEntity::getSecretVersion)
                .max()
                .orElse(0)
            + 1;
    String masked = mask(maskedSummary, secretJson);
    secrets.saveAndFlush(
        new PrivateToolSecretVersionEntity(
            toolId, next, cipher.encrypt(secretJson), masked, now));
    return new Rotation(next, masked, List.copyOf(revoked));
  }

  /** 校验 {@code (tool_id, secret_version)} 存在且未撤销；命中撤销即刻拒绝。 */
  @Override
  public void requireLive(String toolId, Integer secretVersion) {
    if (secretVersion == null)
      throw new CredentialVersionRevoked("CREDENTIAL_VERSION_MISSING", "工具版本没有引用任何凭据版本。");
    var row =
        secrets
            .findByToolIdAndSecretVersion(toolId, secretVersion)
            .orElseThrow(
                () ->
                    new CredentialVersionRevoked(
                        "CREDENTIAL_VERSION_REVOKED", "凭据版本不存在或已被移除。"));
    if (row.revoked())
      throw new CredentialVersionRevoked("CREDENTIAL_VERSION_REVOKED", "凭据版本已撤销，本次调用未发送。");
  }

  /** 解密请求头；只在已持有读锁且已通过 {@link #requireLive} 后调用。 */
  @Override
  public Map<String, String> headers(String toolId, Integer secretVersion) {
    requireLive(toolId, secretVersion);
    var row =
        secrets
            .findByToolIdAndSecretVersion(toolId, secretVersion)
            .orElseThrow(
                () ->
                    new CredentialVersionRevoked(
                        "CREDENTIAL_VERSION_REVOKED", "凭据版本不存在或已被移除。"));
    return parseHeaders(cipher.decrypt(row.getEncryptedSecretJson()));
  }

  /** 仅返回掩码摘要，绝不返回密文或明文。 */
  public List<SecretView> versions(String toolId) {
    return secrets.findByToolIdOrderBySecretVersionDesc(toolId).stream()
        .map(
            row ->
                new SecretView(
                    row.getSecretVersion(), row.getSecretMaskedSummary(), row.getCreatedAt(),
                    row.getRevokedAt()))
        .toList();
  }

  public record SecretView(int secretVersion, String maskedSummary, String createdAt, String revokedAt) {}

  private Map<String, String> parseHeaders(String plainJson) {
    try {
      var node = json.readTree(plainJson);
      var headersNode = node.path("headers");
      if (!headersNode.isObject()) throw new IllegalStateException("凭据缺少 headers 对象。");
      var headers = new LinkedHashMap<String, String>();
      var fields = headersNode.fields();
      while (fields.hasNext()) {
        var entry = fields.next();
        String name = entry.getKey();
        String value = entry.getValue().asText("");
        // 只允许普通请求头，禁止 Host、Content-Length 等会破坏发送契约的头。
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.equals("host") || lower.equals("content-length") || lower.equals("connection"))
          continue;
        headers.put(name, value);
      }
      return Map.copyOf(headers);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("凭据密文格式无法解析。", e);
    }
  }

  /** 掩码摘要：优先使用用户提供的说明，否则按头部名生成「名称 + ****」形式。 */
  /**
   * 生成凭据掩码摘要：**只根据真实凭据内容生成，绝不信任客户端提交的字符串**。
   *
   * <p>参数 {@code ignoredClientSummary} 仅为兼容既有调用保留，不参与结果；返回只包含请求头键名与固定掩码，
   * 不含任何明文、尾部片段或可逆信息。
   */
  private String mask(String ignoredClientSummary, String secretJson) {
    try {
      var node = json.readTree(secretJson);
      var headers = node.path("headers");
      var names = new ArrayList<String>();
      var fields = headers.fields();
      while (fields.hasNext()) names.add(fields.next().getKey());
      if (names.isEmpty()) return "已保存凭据（无请求头）";
      return String.join(", ", names) + " 已配置 ****";
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      return "已保存凭据";
    }
  }
}
