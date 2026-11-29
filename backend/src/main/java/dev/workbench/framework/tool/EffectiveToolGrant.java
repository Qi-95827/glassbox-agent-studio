package dev.workbench.framework.tool;

import dev.workbench.domain.ToolKind;
import java.util.List;
import java.util.Objects;

/**
 * 一次装配中真正授予某个工具的服务端契约。
 *
 * <p>预览、装配快照、实际注册、{@code beforeTool} 与 Gate 5.5 审批全部消费同一份不可变值对象， 杜绝「预览比实际窄」或「页面承诺审批而运行未挂起」。字段含义：
 *
 * <ul>
 *   <li>{@code exposedName}：模型看到的工具名（私有工具带稳定前缀，MCP 为 {@code mcp::slug::name}）；
 *   <li>{@code kind}：执行期受控工具类型，决定预算与风险归类；
 *   <li>{@code sourceKind}/{@code sourceId}/{@code sourceVersion}：来源类别（BUILTIN/PRIVATE/MCP）、稳定 ID 与固定版本；
 *   <li>{@code specSha256}：来源规格摘要（私有工具为 {@code private-tool-v2} 规范摘要，MCP 为固定 schema 摘要）；
 *   <li>{@code effect}：本次调用是否产生外部副作用；
 *   <li>{@code minimumRiskLevel}：服务端强制的最低风险级别，最终风险取 {@code max(策略风险, 本值)}；
 *   <li>{@code allowedPaths}/{@code allowedExtensions}：已与节点授权、任务授权求交后的实际范围。
 * </ul>
 */
public record EffectiveToolGrant(
    String exposedName,
    ToolKind kind,
    String sourceKind,
    String sourceId,
    int sourceVersion,
    String specSha256,
    ToolEffect effect,
    ToolRiskLevel minimumRiskLevel,
    List<String> allowedPaths,
    List<String> allowedExtensions) {

  public static final String SOURCE_BUILTIN = "BUILTIN";
  public static final String SOURCE_PRIVATE = "PRIVATE";
  public static final String SOURCE_MCP = "MCP";

  public EffectiveToolGrant {
    Objects.requireNonNull(exposedName, "工具暴露名不能为空");
    Objects.requireNonNull(kind, "工具类型不能为空");
    sourceKind = sourceKind == null || sourceKind.isBlank() ? SOURCE_BUILTIN : sourceKind;
    sourceId = sourceId == null ? "" : sourceId;
    specSha256 = specSha256 == null ? "" : specSha256;
    effect = effect == null ? ToolEffect.READ_ONLY : effect;
    minimumRiskLevel = minimumRiskLevel == null ? ToolRiskLevel.LOW : minimumRiskLevel;
    allowedPaths = allowedPaths == null ? List.of() : List.copyOf(allowedPaths);
    allowedExtensions = allowedExtensions == null ? List.of() : List.copyOf(allowedExtensions);
  }

  public boolean writable() {
    return effect == ToolEffect.WRITE;
  }

  /** 只有私有与 MCP 来源携带需要参与审批复用的规格摘要。 */
  public boolean digestBound() {
    return !SOURCE_BUILTIN.equals(sourceKind) && !specSha256.isBlank();
  }

  /** 收窄到新的路径集合；用于按节点写集再次求交，绝不扩大范围。 */
  public EffectiveToolGrant narrowTo(List<String> paths) {
    return new EffectiveToolGrant(
        exposedName,
        kind,
        sourceKind,
        sourceId,
        sourceVersion,
        specSha256,
        effect,
        minimumRiskLevel,
        paths,
        allowedExtensions);
  }

  /** 预览与装配共用的展示行，避免两处各写一套裁剪理由。 */
  public record Cropped(
      String exposedName, String sourceKind, String sourceId, int sourceVersion, String reasonCode,
      String reason) {
    public Cropped {
      reasonCode = reasonCode == null ? "" : reasonCode;
      reason = reason == null ? "" : reason;
    }
  }
}
