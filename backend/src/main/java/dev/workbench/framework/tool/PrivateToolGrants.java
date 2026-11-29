package dev.workbench.framework.tool;

import dev.workbench.domain.AgentRole;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 私有工具的授予解析。
 *
 * <p>预览接口与运行装配调用<b>同一个</b>静态入口：角色裁定、扩展名过滤、写集交集的规则只写一次。
 * 任何「预览给了、执行期没给」或反向的差异都必须在这里被发现，而不是散落在两个服务里。
 */
public final class PrivateToolGrants {
  private PrivateToolGrants() {}

  /** 解析结果：已授予契约与逐项裁剪原因。 */
  public record Resolution(
      List<EffectiveToolGrant> granted, List<EffectiveToolGrant.Cropped> cropped) {
    public Resolution {
      granted = List.copyOf(granted);
      cropped = List.copyOf(cropped);
    }

    public static Resolution empty() {
      return new Resolution(List.of(), List.of());
    }
  }

  /**
   * 按角色与节点授权解析全部私有工具。
   *
   * @param readPaths 节点读取授权（已与任务授权求交）
   * @param writePaths 节点写入授权（必须属于读取授权）
   */
  public static Resolution resolve(
      AgentRole role,
      List<PrivateToolSpec> specs,
      List<String> readPaths,
      List<String> writePaths) {
    if (specs == null || specs.isEmpty()) return Resolution.empty();
    var granted = new ArrayList<EffectiveToolGrant>();
    var cropped = new ArrayList<EffectiveToolGrant.Cropped>();
    for (PrivateToolSpec spec : specs) {
      if (spec == null) continue;
      var admission = PrivateToolSpec.decide(role, spec);
      if (!admission.allowed()) {
        cropped.add(crop(spec, admission.reasonCode(), admission.reason()));
        continue;
      }
      List<String> allowed;
      switch (spec.executorKind()) {
        case "READ", "SEARCH" -> {
          allowed = filter(readPaths, spec.fileExtensions());
          if (allowed.isEmpty()) {
            cropped.add(
                crop(
                    spec,
                    "NO_MATCHING_READ_FILE",
                    "节点读取授权中没有该工具允许的扩展名文件。"));
            continue;
          }
        }
        case "WRITE" -> {
          // 写入只认节点写集：读集里的文件即便扩展名匹配也绝不进入写授权。
          allowed = filter(writePaths, spec.fileExtensions());
          if (allowed.isEmpty()) {
            cropped.add(
                crop(spec, "NO_MATCHING_WRITE_FILE", "节点写集与该工具的扩展名没有交集。"));
            continue;
          }
        }
        default -> allowed = List.of();
      }
      granted.add(
          new EffectiveToolGrant(
              spec.exposedName(),
              spec.kind(),
              EffectiveToolGrant.SOURCE_PRIVATE,
              spec.toolId(),
              spec.version(),
              spec.specSha256(),
              spec.effect(),
              spec.minimumRiskLevel(),
              allowed,
              spec.fileExtensions()));
    }
    return new Resolution(granted, cropped);
  }

  /** 路径与扩展名求交；两边任一为空都返回空列表，绝不退化成全量授权。 */
  public static List<String> filter(List<String> paths, List<String> extensions) {
    if (paths == null || paths.isEmpty() || extensions == null || extensions.isEmpty())
      return List.of();
    return paths.stream()
        .filter(path -> path != null && !path.isBlank())
        .filter(
            path ->
                extensions.stream()
                    .map(ext -> ext.toLowerCase(Locale.ROOT))
                    .anyMatch(ext -> path.toLowerCase(Locale.ROOT).endsWith(ext)))
        .distinct()
        .toList();
  }

  private static EffectiveToolGrant.Cropped crop(
      PrivateToolSpec spec, String code, String reason) {
    return new EffectiveToolGrant.Cropped(
        spec.exposedName(), EffectiveToolGrant.SOURCE_PRIVATE, spec.toolId(), 0, code, reason);
  }
}
