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
 * 私有工具不可变版本。
 *
 * <p>发布时冻结声明协议、执行器、风险级别、扩展名与配置；凭据只保存版本号，密文永远不进入版本表。
 */
@Entity
@Table(name = "private_tool_versions")
@IdClass(PrivateToolVersionEntity.Key.class)
public class PrivateToolVersionEntity {
  @Id
  @Column(name = "tool_id", length = 36)
  private String toolId;

  @Id
  @Column(name = "version")
  private int version;

  @Column(name = "name", nullable = false, length = 120)
  private String name;

  @Column(name = "description", nullable = false, length = 300)
  private String description;

  @Column(name = "executor_kind", nullable = false, length = 20)
  private String executorKind;

  @Column(name = "file_extensions_json", nullable = false, length = 2000)
  private String fileExtensionsJson;

  @Column(name = "spec_protocol", nullable = false, length = 32)
  private String specProtocol;

  @Column(name = "risk_level", nullable = false, length = 16)
  private String riskLevel;

  @JdbcTypeCode(SqlTypes.LONGVARCHAR)
  @Column(name = "config_json")
  private String configJson;

  @Column(name = "secret_version")
  private Integer secretVersion;

  @Column(name = "spec_sha256", nullable = false, length = 64)
  private String specSha256;

  @Column(name = "created_at", nullable = false, length = 40)
  private String createdAt;

  protected PrivateToolVersionEntity() {}

  public PrivateToolVersionEntity(
      String toolId,
      int version,
      String name,
      String description,
      String executorKind,
      String fileExtensionsJson,
      String specSha256,
      String createdAt) {
    this(
        toolId,
        version,
        name,
        description,
        executorKind,
        fileExtensionsJson,
        "private-tool-v1",
        "LOW",
        null,
        null,
        specSha256,
        createdAt);
  }

  public PrivateToolVersionEntity(
      String toolId,
      int version,
      String name,
      String description,
      String executorKind,
      String fileExtensionsJson,
      String specProtocol,
      String riskLevel,
      String configJson,
      Integer secretVersion,
      String specSha256,
      String createdAt) {
    this.toolId = toolId;
    this.version = version;
    this.name = name;
    this.description = description;
    this.executorKind = executorKind;
    this.fileExtensionsJson = fileExtensionsJson;
    this.specProtocol = specProtocol;
    this.riskLevel = riskLevel;
    this.configJson = configJson;
    this.secretVersion = secretVersion;
    this.specSha256 = specSha256;
    this.createdAt = createdAt;
  }

  public String getToolId() {
    return toolId;
  }

  public int getVersion() {
    return version;
  }

  public String getName() {
    return name;
  }

  public String getDescription() {
    return description;
  }

  public String getExecutorKind() {
    return executorKind;
  }

  public String getFileExtensionsJson() {
    return fileExtensionsJson;
  }

  public String getSpecProtocol() {
    return specProtocol;
  }

  public String getRiskLevel() {
    return riskLevel;
  }

  public String getConfigJson() {
    return configJson;
  }

  public Integer getSecretVersion() {
    return secretVersion;
  }

  public String getSpecSha256() {
    return specSha256;
  }

  public String getCreatedAt() {
    return createdAt;
  }

  public static class Key implements Serializable {
    private String toolId;
    private int version;

    public Key() {}

    public Key(String toolId, int version) {
      this.toolId = toolId;
      this.version = version;
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof Key key
          && Objects.equals(toolId, key.toolId)
          && version == key.version;
    }

    @Override
    public int hashCode() {
      return Objects.hash(toolId, version);
    }
  }
}
