package dev.workbench.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 携密工具的一个凭据版本。
 *
 * <p>密文只在此表保存，摘要用于前端确认轮换对象；撤销后保留行，历史密文不进入配方、轨迹与审批材料。
 */
@Entity
@Table(name = "private_tool_secret_versions")
@IdClass(PrivateToolSecretVersionEntity.Key.class)
public class PrivateToolSecretVersionEntity {
  @Id
  @Column(name = "tool_id", length = 36)
  private String toolId;

  @Id
  @Column(name = "secret_version")
  private int secretVersion;

  @JdbcTypeCode(SqlTypes.LONGVARCHAR)
  @Column(name = "encrypted_secret_json", nullable = false)
  private String encryptedSecretJson;

  @Column(name = "secret_masked_summary", length = 500)
  private String secretMaskedSummary;

  @Column(name = "created_at", nullable = false, length = 40)
  private String createdAt;

  @Column(name = "revoked_at", length = 40)
  private String revokedAt;

  protected PrivateToolSecretVersionEntity() {}

  public PrivateToolSecretVersionEntity(
      String toolId,
      int secretVersion,
      String encryptedSecretJson,
      String secretMaskedSummary,
      String createdAt) {
    this.toolId = toolId;
    this.secretVersion = secretVersion;
    this.encryptedSecretJson = encryptedSecretJson;
    this.secretMaskedSummary = secretMaskedSummary;
    this.createdAt = createdAt;
  }

  /** 撤销只写时间戳，密文本身保留用于审计与历史版本核对。 */
  public void revoke(String revokedAt) {
    this.revokedAt = revokedAt;
  }

  public boolean revoked() {
    return revokedAt != null && !revokedAt.isBlank();
  }

  public String getToolId() {
    return toolId;
  }

  public int getSecretVersion() {
    return secretVersion;
  }

  public String getEncryptedSecretJson() {
    return encryptedSecretJson;
  }

  public String getSecretMaskedSummary() {
    return secretMaskedSummary;
  }

  public String getCreatedAt() {
    return createdAt;
  }

  public String getRevokedAt() {
    return revokedAt;
  }

  public static class Key implements Serializable {
    private String toolId;
    private int secretVersion;

    public Key() {}

    public Key(String toolId, int secretVersion) {
      this.toolId = toolId;
      this.secretVersion = secretVersion;
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof Key key
          && Objects.equals(toolId, key.toolId)
          && secretVersion == key.secretVersion;
    }

    @Override
    public int hashCode() {
      return Objects.hash(toolId, secretVersion);
    }
  }
}
