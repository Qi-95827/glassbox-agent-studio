package dev.workbench.studio;

import dev.workbench.studio.BlueprintModels.BlueprintView;
import dev.workbench.studio.BlueprintModels.Draft;
import dev.workbench.studio.BlueprintModels.LaunchRequest;
import dev.workbench.studio.BlueprintModels.LaunchView;
import dev.workbench.studio.BlueprintModels.PublishRequest;
import dev.workbench.studio.BlueprintModels.UpdateRequest;
import dev.workbench.studio.BlueprintModels.ValidationResult;
import dev.workbench.studio.BlueprintModels.VersionView;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 三栏拖拽工作室入口。
 *
 * <p>鉴权与 CSRF 严格继承既有 {@code AuthenticationFilter} 与 {@code SecurityConfiguration}：
 * 未初始化账号时为单机 {@code LOCAL} 归属，初始化后强制登录态 + 写请求 CSRF，跨用户引用统一 404。
 */
@RestController
@RequestMapping("/api/studio")
public class WorkflowStudioController {
  private final BlueprintService blueprints;
  private final BlueprintLaunchService launches;

  public WorkflowStudioController(BlueprintService blueprints, BlueprintLaunchService launches) {
    this.blueprints = blueprints;
    this.launches = launches;
  }

  @GetMapping("/blueprints")
  List<BlueprintView> list() {
    return blueprints.list();
  }

  @PostMapping("/blueprints")
  BlueprintView create(@RequestBody Draft draft) {
    return blueprints.create(draft);
  }

  @GetMapping("/blueprints/{id}")
  BlueprintView get(@PathVariable String id) {
    return blueprints.get(id);
  }

  /** 条件更新：草稿摘要不匹配返回 409。 */
  @PutMapping("/blueprints/{id}")
  BlueprintView update(@PathVariable String id, @RequestBody UpdateRequest request) {
    return blueprints.update(id, request);
  }

  /** 只读校验：无副作用，可被画布实时调用。 */
  @PostMapping("/blueprints/validate")
  ValidationResult validate(@RequestBody Draft draft) {
    return blueprints.validate(draft);
  }

  @PostMapping("/blueprints/{id}/publish")
  VersionView publish(@PathVariable String id, @RequestBody PublishRequest request) {
    return blueprints.publish(id, request);
  }

  @PostMapping("/blueprints/{id}/archive")
  BlueprintView archive(@PathVariable String id) {
    return blueprints.archive(id);
  }

  @GetMapping("/blueprints/{id}/versions")
  List<VersionView> versions(@PathVariable String id) {
    return blueprints.versions(id);
  }

  @GetMapping("/blueprints/{id}/versions/{version}")
  VersionView version(@PathVariable String id, @PathVariable int version) {
    return blueprints.version(id, version);
  }

  /** 按工作区展开并启动；可选 {@code clientRequestId} 作为幂等键。 */
  @PostMapping("/blueprints/{id}/versions/{version}/launch")
  LaunchView launch(
      @PathVariable String id,
      @PathVariable int version,
      @RequestBody LaunchRequest request) {
    return launches.launch(id, version, request);
  }
}
