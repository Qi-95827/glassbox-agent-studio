package dev.workbench.privateagent;

import static dev.workbench.privateagent.PrivateComponentSupport.readList;
import static dev.workbench.privateagent.PrivateComponentSupport.requireEditable;
import static dev.workbench.privateagent.PrivateComponentSupport.text;
import static dev.workbench.privateagent.PrivateComponentSupport.write;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.domain.ExecutionScopeResolver;
import dev.workbench.domain.WorkbenchIds;
import dev.workbench.domain.WorkbenchTime;
import dev.workbench.framework.tool.PrivateToolSpec;
import dev.workbench.persistence.entity.PrivateToolEntity;
import dev.workbench.persistence.entity.PrivateToolVersionEntity;
import dev.workbench.persistence.repository.PrivateToolRepository;
import dev.workbench.persistence.repository.PrivateToolVersionRepository;
import dev.workbench.privateagent.PrivateComponentModels.ComponentRef;
import dev.workbench.privateagent.PrivateComponentModels.ToolRequest;
import dev.workbench.privateagent.PrivateComponentModels.ToolView;
import java.util.List;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 私有工具配置的草稿、发布版本与归档。
 *
 * <p>v2 契约：保存时冻结执行器、风险、扩展名与配置，并计算 {@code private-tool-v2} 规范摘要；HTTP 工具必须
 * 引用一个有效凭据版本，轮换与「发布引用新版本的工具版本」在同一事务内完成，凭据明文永不返回。
 */
@Service
public class PrivateToolConfigService {
  private final PrivateToolRepository tools;
  private final PrivateToolVersionRepository toolVersions;
  private final PrivateToolSecretService secrets;
  private final ExecutionScopeResolver scopes;
  private final ObjectMapper json;
  private final TransactionTemplate transactions;

  public PrivateToolConfigService(
      PrivateToolRepository tools,
      PrivateToolVersionRepository toolVersions,
      PrivateToolSecretService secrets,
      ExecutionScopeResolver scopes,
      ObjectMapper json,
      TransactionTemplate transactions) {
    this.tools = tools;
    this.toolVersions = toolVersions;
    this.secrets = secrets;
    this.scopes = scopes;
    this.json = json;
    this.transactions = transactions;
  }

  public List<ToolView> tools() {
    return tools.findAllByOwnerScopeKeyOrderByUpdatedAtDesc(scope()).stream()
        .map(this::toolView)
        .toList();
  }

  @Transactional
  public ToolView createTool(ToolRequest request) {
    validateTool(request);
    var row =
        new PrivateToolEntity(
            WorkbenchIds.newId(),
            scope(),
            request.name().strip(),
            WorkbenchTime.now());
    applyDraft(row, request);
    // 草稿摘要非空约束：先按「尚无凭据版本」的规格算出摘要再落行，凭据落库后再重算一次。
    PrivateToolSpec draftSpec = specOf(row);
    row.setSpecProtocol(draftSpec.specProtocol());
    row.setRiskLevel(draftSpec.riskLevel());
    row.setConfigJson(draftSpec.configJson());
    row.setDraftSha256(draftSpec.specSha256());
    Integer secretVersion = null;
    if ("HTTP".equals(row.getExecutorKind()) && hasText(request.secretJson())) {
      // 凭据表的外键要求工具行已存在；此行已带合法草稿摘要，不再触发非空约束。
      tools.saveAndFlush(row);
      secretVersion =
          secrets
              .rotateInTransaction(row.getId(), request.secretJson(), request.secretMaskedSummary())
              .secretVersion();
      row.setSecretVersion(secretVersion);
    }
    PrivateToolSpec spec = specOf(row);
    row.setSpecProtocol(spec.specProtocol());
    row.setRiskLevel(spec.riskLevel());
    row.setConfigJson(spec.configJson());
    row.setDraftSha256(spec.specSha256());
    row.setUpdatedAt(WorkbenchTime.now());
    return toolView(tools.saveAndFlush(row));
  }

  /**
   * 更新草稿；携带新凭据时在同一事务内轮换并引用新版本。
   *
   * <p>写锁覆盖提交：轮换提交后的发送一定看到撤销，提交前开始的发送保留旧结果。
   */
  public ToolView updateTool(String id, ToolRequest request) {
    validateTool(request);
    var lock = secrets.lockFor(id).writeLock();
    lock.lock();
    try {
      ToolView view =
          transactions.execute(
              status -> {
                var row = ownTool(id);
                requireEditable(row.getStatus());
                applyDraft(row, request);
                if ("HTTP".equals(row.getExecutorKind()) && hasText(request.secretJson())) {
                  var rotation =
                      secrets.rotateInTransaction(
                          row.getId(), request.secretJson(), request.secretMaskedSummary());
                  row.setSecretVersion(rotation.secretVersion());
                }
                PrivateToolSpec spec = specOf(row);
                row.setSpecProtocol(spec.specProtocol());
                row.setRiskLevel(spec.riskLevel());
                row.setConfigJson(spec.configJson());
                row.setDraftSha256(spec.specSha256());
                row.setUpdatedAt(WorkbenchTime.now());
                return toolView(tools.saveAndFlush(row));
              });
      if (view == null) throw new IllegalStateException("工具更新事务未提交。");
      return view;
    } finally {
      lock.unlock();
    }
  }

  /**
   * 单独轮换凭据：写锁在事务**外层**获取并持有到事务提交/回滚之后。
   *
   * <p>同一事务内完成「撤销旧版本 + 写入新版本 + 发布引用新凭据与新 specSha256 的新工具版本」，
   * 并发发送不会看到「已撤销但未发布」的中间态。
   */
  public ToolView rotateSecret(String id, String secretJson, String maskedSummary) {
    var row = ownTool(id);
    requireEditable(row.getStatus());
    if (!"HTTP".equals(row.getExecutorKind()))
      throw new IllegalArgumentException("只有受控 HTTP 工具需要轮换凭据。");
    var lock = secrets.lockFor(id).writeLock();
    lock.lock();
    try {
      return transactions.execute(
          status -> {
            var rotation = secrets.rotateInTransaction(id, secretJson, maskedSummary);
            row.setSecretVersion(rotation.secretVersion());
            row.setUpdatedAt(WorkbenchTime.now());
            PrivateToolSpec spec = specOf(row);
            publishVersion(row, spec, WorkbenchTime.now());
            row.setStatus("PUBLISHED");
            return toolView(tools.saveAndFlush(row));
          });
    } finally {
      lock.unlock();
    }
  }

  /** 在当前事务内写入一条新版本并推进当前版本号；调用方负责保存工具行。 */
  private void publishVersion(PrivateToolEntity row, PrivateToolSpec spec, String now) {
    int version = row.getCurrentVersion() + 1;
    toolVersions.saveAndFlush(
        new PrivateToolVersionEntity(
            row.getId(),
            version,
            row.getName(),
            row.getDescription(),
            spec.executorKind(),
            row.getFileExtensionsJson(),
            spec.specProtocol(),
            spec.riskLevel(),
            spec.configJson(),
            spec.secretVersion(),
            spec.specSha256(),
            now));
    row.setCurrentVersion(version);
  }

  @Transactional
  public ToolView publishTool(String id) {
    var row = ownTool(id);
    requireEditable(row.getStatus());
    PrivateToolSpec spec = specOf(row);
    if ("HTTP".equals(spec.executorKind()) && spec.secretVersion() == null)
      throw new IllegalArgumentException("受控 HTTP 工具发布前必须先保存凭据。");
    if (spec.secretVersion() != null) secrets.requireLive(row.getId(), spec.secretVersion());
    int version = row.getCurrentVersion() + 1;
    String now = WorkbenchTime.now();
    toolVersions.saveAndFlush(
        new PrivateToolVersionEntity(
            row.getId(),
            version,
            row.getName(),
            row.getDescription(),
            spec.executorKind(),
            row.getFileExtensionsJson(),
            spec.specProtocol(),
            spec.riskLevel(),
            spec.configJson(),
            spec.secretVersion(),
            spec.specSha256(),
            now));
    row.setCurrentVersion(version);
    row.setStatus("PUBLISHED");
    row.setUpdatedAt(now);
    return toolView(tools.saveAndFlush(row));
  }

  @Transactional
  public ToolView archiveTool(String id) {
    var row = ownTool(id);
    row.setStatus("ARCHIVED");
    row.setArchivedAt(WorkbenchTime.now());
    row.setUpdatedAt(row.getArchivedAt());
    return toolView(tools.saveAndFlush(row));
  }

  public List<ToolView> toolVersions(String id) {
    ownTool(id);
    return toolVersions.findByToolIdOrderByVersionDesc(id).stream()
        .map(
            row -> {
              PrivateToolSpec spec = specOf(row);
              return new ToolView(
                  row.getToolId(),
                  row.getName(),
                  row.getDescription(),
                  spec.executorKind(),
                  executorLabel(spec),
                  readList(json, row.getFileExtensionsJson()),
                  "PUBLISHED",
                  row.getVersion(),
                  false,
                  null,
                  row.getCreatedAt(),
                  spec.specProtocol(),
                  spec.riskLevel(),
                  spec.configJson(),
                  spec.secretVersion(),
                  secretSummary(row.getToolId(), spec.secretVersion()),
                  spec.http() == null ? null : spec.http().origin(),
                  spec.http() == null ? null : spec.http().method());
            })
        .toList();
  }

  /** Agent 发布时固定引用版本；归属或发布状态不符即拒绝。 */
  PrivateToolVersionEntity resolveVersion(ComponentRef ref) {
    if (ref == null || ref.id() == null) throw new IllegalArgumentException("工具引用为空。");
    var tool =
        tools
            .findByIdAndOwnerScopeKey(ref.id(), scope())
            .orElseThrow(() -> new IllegalArgumentException("工具不存在或无权访问：" + ref.id()));
    if (!"PUBLISHED".equals(tool.getStatus()))
      throw new IllegalArgumentException("工具未发布：" + tool.getName());
    int version = ref.version() == null ? tool.getCurrentVersion() : ref.version();
    return toolVersions
        .findByToolIdAndVersion(ref.id(), version)
        .orElseThrow(
            () -> new IllegalArgumentException("工具版本不存在：" + ref.id() + " v" + version));
  }

  /** 把发布版本解析成可参与装配的规范声明；历史 v1 行按只读协议解析。 */
  PrivateToolSpec specOf(PrivateToolVersionEntity row) {
    return PrivateToolSpec.parse(
            json,
            row.getToolId(),
            row.getName(),
            row.getDescription(),
            row.getExecutorKind(),
            row.getSpecProtocol(),
            row.getRiskLevel(),
            row.getFileExtensionsJson(),
            row.getConfigJson(),
            row.getSecretVersion())
        .withVersion(row.getVersion());
  }

  private PrivateToolSpec specOf(PrivateToolEntity row) {
    return PrivateToolSpec.parse(
        json,
        row.getId(),
        row.getName(),
        row.getDescription(),
        row.getExecutorKind(),
        row.getSpecProtocol(),
        row.getRiskLevel(),
        row.getFileExtensionsJson(),
        row.getConfigJson(),
        row.getSecretVersion());
  }

  private ToolView toolView(PrivateToolEntity row) {
    PrivateToolSpec spec = specOf(row);
    boolean changed =
        row.getCurrentVersion() < 1
            || !spec
                .specSha256()
                .equals(
                    toolVersions
                        .findByToolIdAndVersion(row.getId(), row.getCurrentVersion())
                        .map(PrivateToolVersionEntity::getSpecSha256)
                        .orElse(""));
    return new ToolView(
        row.getId(),
        row.getName(),
        row.getDescription(),
        spec.executorKind(),
        executorLabel(spec),
        spec.fileExtensions(),
        row.getStatus(),
        row.getCurrentVersion(),
        changed,
        row.getArchivedAt(),
        row.getUpdatedAt(),
        spec.specProtocol(),
        spec.riskLevel(),
        spec.configJson(),
        row.getSecretVersion(),
        secretSummary(row.getId(), row.getSecretVersion()),
        spec.http() == null ? null : spec.http().origin(),
        spec.http() == null ? null : spec.http().method());
  }

  private String secretSummary(String toolId, Integer secretVersion) {
    if (secretVersion == null) return null;
    return secrets.versions(toolId).stream()
        .filter(view -> view.secretVersion() == secretVersion)
        .map(PrivateToolSecretService.SecretView::maskedSummary)
        .findFirst()
        .orElse(null);
  }

  private static String executorLabel(PrivateToolSpec spec) {
    return switch (spec.executorKind()) {
      case "SEARCH" -> "授权搜索";
      case "WRITE" -> "受控单文件写入";
      case "HTTP" -> "受控 HTTP 调用";
      default -> "授权读取";
    };
  }

  /** 草稿字段写入；协议与摘要统一由 {@link PrivateToolSpec} 计算，不在这里手拼。 */
  private void applyDraft(PrivateToolEntity row, ToolRequest request) {
    row.setName(request.name().strip());
    row.setDescription(request.description().strip());
    row.setExecutorKind(request.executorKind().strip().toUpperCase(java.util.Locale.ROOT));
    List<String> extensions =
        request.fileExtensions() == null
            ? List.of()
            : request.fileExtensions().stream()
                .map(PrivateComponentSupport::normalizeExtension)
                .distinct()
                .toList();
    row.setFileExtensionsJson(write(json, extensions));
    boolean legacyReadOnly =
        "READ".equals(row.getExecutorKind()) || "SEARCH".equals(row.getExecutorKind());
    boolean v2 =
        request.specProtocol() != null
            || request.configJson() != null
            || request.secretJson() != null
            || !legacyReadOnly;
    // 只要执行器不是历史只读两种，或显式声明 v2，就按 v2 协议保存。
    row.setSpecProtocol(
        request.specProtocol() == null || request.specProtocol().isBlank()
            ? (v2 ? PrivateToolSpec.PROTOCOL_V2 : PrivateToolSpec.PROTOCOL_V1)
            : request.specProtocol().strip());
    row.setRiskLevel(request.riskLevel() == null ? null : request.riskLevel().strip().toUpperCase(java.util.Locale.ROOT));
    row.setConfigJson(request.configJson() == null ? null : request.configJson().strip());
  }

  private void validateTool(ToolRequest request) {
    if (request == null) throw new IllegalArgumentException("工具配置不能为空。");
    text(request.name(), 120, "工具名称");
    text(request.description(), 300, "工具说明");
    String executor =
        request.executorKind() == null
            ? ""
            : request.executorKind().strip().toUpperCase(java.util.Locale.ROOT);
    if (!PrivateToolSpec.EXECUTORS.contains(executor))
      throw new IllegalArgumentException("私有工具执行器只允许读取、搜索、受控写入或受控 HTTP。");
    boolean needsExtensions = !"HTTP".equals(executor);
    if (needsExtensions
        && (request.fileExtensions() == null || request.fileExtensions().isEmpty()))
      throw new IllegalArgumentException("请至少填写一个允许的文件扩展名，例如 .jsx。");
    if (request.fileExtensions() != null && request.fileExtensions().size() > 10)
      throw new IllegalArgumentException("文件扩展名最多 10 个。");
    if ("WRITE".equals(executor) && (!needsExtensions))
      throw new IllegalArgumentException("受控写入必须声明允许的文件扩展名。");
  }

  private static boolean hasText(String value) {
    return value != null && !value.isBlank();
  }

  private PrivateToolEntity ownTool(String id) {
    return tools
        .findByIdAndOwnerScopeKey(id, scope())
        .orElseThrow(() -> new EmptyResultDataAccessException(1));
  }

  private String scope() {
    return scopes.current().ownerScopeKey();
  }
}
