package dev.workbench.studio;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.domain.ExecutionScopeResolver;
import dev.workbench.domain.WorkbenchTime;
import dev.workbench.studio.BlueprintModels.BlueprintView;
import dev.workbench.studio.BlueprintModels.Draft;
import dev.workbench.studio.BlueprintModels.PublishRequest;
import dev.workbench.studio.BlueprintModels.UpdateRequest;
import dev.workbench.studio.BlueprintModels.ValidationResult;
import dev.workbench.studio.BlueprintModels.VersionView;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 蓝图草稿、只读校验、发布与归档。
 *
 * <p>并发契约：{@code update} 用「草稿摘要仍等于期望值」做条件更新（0 行即 409）；{@code publish}/{@code archive}
 * 先 {@code SELECT ... FOR UPDATE} 锁蓝图行再复核状态，因此并发发布只会分配一个版本号。
 */
@Service
public class BlueprintService {
  private final StudioStore store;
  private final ExecutionScopeResolver scopes;
  private final ObjectMapper json;

  public BlueprintService(StudioStore store, ExecutionScopeResolver scopes, ObjectMapper json) {
    this.store = store;
    this.scopes = scopes;
    this.json = json;
  }

  public List<BlueprintView> list() {
    return store.list(scope()).stream().map(this::view).toList();
  }

  public BlueprintView get(String id) {
    return view(require(id));
  }

  @Transactional
  public BlueprintView create(Draft draft) {
    requireValid(draft);
    var normalized = BlueprintGraph.normalize(json, draft);
    String id =
        store.insert(
            scope(),
            normalized.draft().name(),
            normalized.draft().description(),
            normalized.draft(),
            normalized.digest());
    return view(require(id));
  }

  /** 条件更新；草稿摘要不匹配或已归档返回 409，绝不静默覆盖他人编辑。 */
  @Transactional
  public BlueprintView update(String id, UpdateRequest request) {
    if (request == null || request.draft() == null) throw new IllegalArgumentException("草稿不能为空。");
    if (request.expectedDraftSha256() == null)
      throw new IllegalArgumentException("必须携带期望的草稿摘要。");
    requireValid(request.draft());
    var normalized = BlueprintGraph.normalize(json, request.draft());
    int updated =
        store.updateIfDigestMatches(
            id,
            scope(),
            request.expectedDraftSha256(),
            normalized.draft().name(),
            normalized.draft().description(),
            normalized.draft(),
            normalized.digest());
    if (updated != 1)
      throw new ResponseStatusException(
          HttpStatus.CONFLICT, "蓝图已被其他请求修改或已归档，请刷新后重试。");
    return view(require(id));
  }

  /** 只读校验：同时跑结构冲突与蓝图业务规则，不写任何行。 */
  public ValidationResult validate(Draft draft) {
    var errors = new ArrayList<>(BlueprintGraph.validate(draft));
    if (errors.isEmpty()) {
      var normalized = BlueprintGraph.normalize(json, BlueprintGraph.withNormalizedBreakpoints(draft));
      return new ValidationResult(
          true,
          normalized.digest(),
          List.of(),
          List.of("BREAKPOINT_NORMALIZED_TO_RECEIVER"));
    }
    return new ValidationResult(false, null, errors, List.of());
  }

  /**
   * 发布不可变版本。
   *
   * <p>锁行后复核：未归档、摘要一致、结构有效；随后分配 {@code current_version + 1} 并原子写入版本与全部子表。
   */
  @Transactional
  public VersionView publish(String id, PublishRequest request) {
    if (request == null || request.expectedDraftSha256() == null)
      throw new IllegalArgumentException("发布必须携带期望的草稿摘要。");
    var row =
        store
            .lock(id, scope())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "蓝图不存在。"));
    if ("ARCHIVED".equals(row.status()))
      throw new ResponseStatusException(HttpStatus.CONFLICT, "已归档的蓝图不能发布。");
    if (!row.draftSha256().equals(request.expectedDraftSha256()))
      throw new ResponseStatusException(HttpStatus.CONFLICT, "草稿摘要已变化，请刷新后重新发布。");
    var draft = BlueprintGraph.read(json, row.draftGraphJson());
    var errors = BlueprintGraph.validate(draft);
    if (!errors.isEmpty())
      throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "蓝图校验未通过：" + errors);
    var normalized = BlueprintGraph.withNormalizedBreakpoints(draft);
    int version = row.currentVersion() + 1;
    String graphSha256 = BlueprintGraph.digest(json, normalized);
    store.insertVersion(
        id,
        version,
        BlueprintGraph.normalizedScope(normalized.requiredScope()),
        normalized.maxAttempts() == null ? 2 : normalized.maxAttempts(),
        graphSha256,
        normalized);
    return versionView(store.version(id, version).orElseThrow());
  }

  @Transactional
  public BlueprintView archive(String id) {
    var row =
        store
            .lock(id, scope())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "蓝图不存在。"));
    if ("ARCHIVED".equals(row.status())) throw conflict("蓝图已归档。");
    if (store.archive(id, scope()) != 1) throw conflict("蓝图状态已变化，请刷新后重试。");
    return view(require(id));
  }

  public List<VersionView> versions(String id) {
    require(id);
    return store.versions(id).stream().map(this::versionView).toList();
  }

  public VersionView version(String id, int version) {
    require(id);
    return store
        .version(id, version)
        .map(this::versionView)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "蓝图版本不存在。"));
  }

  private BlueprintView view(StudioStore.BlueprintRow row) {
    return new BlueprintView(
        row.id(),
        row.name(),
        row.description(),
        row.status(),
        row.currentVersion(),
        row.draftSha256(),
        row.updatedAt(),
        row.archivedAt(),
        BlueprintGraph.read(json, row.draftGraphJson()));
  }

  private VersionView versionView(StudioStore.VersionRow row) {
    return new VersionView(
        row.blueprintId(),
        row.version(),
        row.requiredScope(),
        row.maxAttempts(),
        row.graphSha256(),
        row.createdAt(),
        BlueprintGraph.read(json, row.snapshotJson()));
  }

  private void requireValid(Draft draft) {
    var errors = BlueprintGraph.validate(draft);
    if (!errors.isEmpty())
      throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "蓝图校验未通过：" + errors);
  }

  private StudioStore.BlueprintRow require(String id) {
    return store
        .find(id, scope())
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "蓝图不存在。"));
  }

  private String scope() {
    return scopes.current().ownerScopeKey();
  }

  private static ResponseStatusException conflict(String message) {
    return new ResponseStatusException(HttpStatus.CONFLICT, message);
  }

  /** 供启动服务复用：读取并校验指定版本。 */
  StudioStore.VersionRow requireVersion(String blueprintId, int version) {
    require(blueprintId);
    return store
        .version(blueprintId, version)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "蓝图版本不存在。"));
  }

  String ownerScopeKey() {
    return scope();
  }

  static String now() {
    return WorkbenchTime.now();
  }
}
