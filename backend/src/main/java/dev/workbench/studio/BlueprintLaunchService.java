package dev.workbench.studio;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.domain.AgentRole;
import dev.workbench.domain.ExecutionScopeResolver;
import dev.workbench.domain.ModelMode;
import dev.workbench.domain.RunLimits;
import dev.workbench.domain.Scenario;
import dev.workbench.domain.TaskDefinition;
import dev.workbench.domain.TaskEntryKind;
import dev.workbench.framework.agent.definition.AgentDefinitionCatalog;
import dev.workbench.framework.agent.definition.AgentDefinitionRef;
import dev.workbench.framework.workflow.plan.CandidateRunPlan;
import dev.workbench.framework.workflow.plan.PlanNodeSpec;
import dev.workbench.planning.BlueprintRunLauncher;
import dev.workbench.studio.BlueprintModels.Draft;
import dev.workbench.studio.BlueprintModels.LaunchRequest;
import dev.workbench.studio.BlueprintModels.LaunchView;
import dev.workbench.studio.BlueprintModels.Node;
import dev.workbench.studio.BlueprintModels.RevisionEdge;
import dev.workbench.workspace.WorkspaceAuthorizationService;
import dev.workbench.workspace.WorkspaceService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 蓝图启动：幂等键校验 + 工作区展开 + 写集互斥 + 单事务物化。
 *
 * <p>已知边界（本迭代显式声明）：路径模式目前只接受字面相对路径，含通配符的模式直接拒绝（{@code GLOB_NOT_SUPPORTED}），
 * 以避免把 {@code src/**} 误展开成整个目录；写集互斥使用本类实现的显式两两不相交校验，而不是复用候选计划冲突分析器。
 */
@Service
public class BlueprintLaunchService {
  private static final RunLimits DEFAULT_LIMITS = new RunLimits(12, 12, 6, null, 3, 240, 10, 10);

  private final BlueprintService blueprints;
  private final StudioStore store;
  private final ExecutionScopeResolver scopes;
  private final WorkspaceService workspaces;
  private final WorkspaceAuthorizationService authorizations;
  private final AgentDefinitionCatalog definitions;
  private final BlueprintRunLauncher launcher;
  private final dev.workbench.store.RunRecordReadPort records;
  private final ObjectMapper json;

  public BlueprintLaunchService(
      BlueprintService blueprints,
      StudioStore store,
      ExecutionScopeResolver scopes,
      WorkspaceService workspaces,
      WorkspaceAuthorizationService authorizations,
      AgentDefinitionCatalog definitions,
      BlueprintRunLauncher launcher,
      dev.workbench.store.RunRecordReadPort records,
      ObjectMapper json) {
    this.blueprints = blueprints;
    this.store = store;
    this.scopes = scopes;
    this.workspaces = workspaces;
    this.authorizations = authorizations;
    this.definitions = definitions;
    this.launcher = launcher;
    this.records = records;
    this.json = json;
  }

  /**
   * 启动一次蓝图运行。
   *
   * <p>同一 {@code (owner, clientRequestId)}：同参返回原运行（{@code replayed=true}）；异参返回 409。
   */
  @Transactional
  public LaunchView launch(String blueprintId, int version, LaunchRequest request) {
    if (request == null) throw new IllegalArgumentException("启动请求不能为空。");
    boolean idempotent = request.clientRequestId() != null && !request.clientRequestId().isBlank();
    String requestSha = requestDigest(blueprintId, version, request);
    if (idempotent) {
      var existing = store.findLaunch(scope(), request.clientRequestId().strip());
      if (existing.isPresent()) {
        if (!existing.get().requestSha256().equals(requestSha))
          throw new ResponseStatusException(
              HttpStatus.CONFLICT, "同一幂等键已用于不同参数的启动请求。");
        return new LaunchView(existing.get().runId(), taskId(existing.get().runId()), null, true);
      }
    }
    var versionRow = blueprints.requireVersion(blueprintId, version);
    var snapshot = BlueprintGraph.read(json, versionRow.snapshotJson());
    String workspaceId = requireOwnedWorkspace(request.workspaceId());
    String scopeType = BlueprintGraph.normalizedScope(snapshot.requiredScope());
    boolean writeScope = "WORKSPACE_WRITE_AUTHORIZED".equals(scopeType);
    if (writeScope && workspaceId == null)
      throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "写入蓝图必须指定工作区。");
    var expanded = expand(snapshot, workspaceId);
    requireDisjointWrites(expanded);
    var prepared =
        authorizations.prepare(
            workspaceId,
            expanded.allFiles(),
            List.of(),
            List.of());
    var plan = plan(snapshot, expanded);
    var task =
        task(
            request,
            snapshot,
            workspaceId,
            writeScope,
            prepared.effectiveFiles());
    String runId = UUID.randomUUID().toString();
    launcher.launch(
        new BlueprintRunLauncher.Launch(
            task,
            UUID.fromString(runId),
            DEFAULT_LIMITS,
            plan,
            prepared,
            "蓝图「" + snapshot.name() + "」v" + version + " 已按工作区展开并启动。"));
    if (idempotent) {
      store.insertLaunch(
          scope(),
          request.clientRequestId().strip(),
          requestSha,
          blueprintId,
          version,
          runId);
    }
    return new LaunchView(runId, task.id().toString(), workspaceId, false);
  }

  /** 逐节点展开后的文件集合。 */
  private record Expanded(Map<String, List<String>> reads, Map<String, List<String>> writes) {
    List<String> allFiles() {
      var files = new LinkedHashSet<String>();
      reads.values().forEach(files::addAll);
      writes.values().forEach(files::addAll);
      return List.copyOf(files);
    }
  }

  private Expanded expand(Draft snapshot, String workspaceId) {
    var reads = new LinkedHashMap<String, List<String>>();
    var writes = new LinkedHashMap<String, List<String>>();
    for (var node : snapshot.nodes()) {
      reads.put(node.key(), literal(node.key(), node.readPatterns(), "read"));
      writes.put(node.key(), literal(node.key(), node.writePatterns(), "write"));
      if (!reads.get(node.key()).containsAll(writes.get(node.key())))
        throw new ResponseStatusException(
            HttpStatus.UNPROCESSABLE_ENTITY, "节点写入范围必须属于读取范围：" + node.key());
      if (workspaceId == null && !reads.get(node.key()).isEmpty())
        throw new ResponseStatusException(
            HttpStatus.UNPROCESSABLE_ENTITY, "纯文本蓝图不能声明工作区文件：" + node.key());
    }
    return new Expanded(reads, writes);
  }

  /** 只接受字面相对路径；通配符一律拒绝，避免「模式匹配整个目录」造成超授权。 */
  private List<String> literal(String nodeKey, List<String> patterns, String kind) {
    var result = new ArrayList<String>();
    for (String pattern : patterns) {
      if (pattern == null || pattern.isBlank()) continue;
      String value = pattern.strip().replace('\\', '/');
      if (value.contains("*") || value.contains("?") || value.contains("["))
        throw new ResponseStatusException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "GLOB_NOT_SUPPORTED：" + nodeKey + " 的" + kind + "模式含通配符，当前只接受字面相对路径。");
      if (value.startsWith("/") || value.contains(".."))
        throw new ResponseStatusException(
            HttpStatus.UNPROCESSABLE_ENTITY, "路径必须是工作区内的相对路径：" + value);
      result.add(value);
    }
    return List.copyOf(new LinkedHashSet<>(result));
  }

  /** 写集必须两两不相交：同一文件不允许被两个节点同时声明写入。 */
  private void requireDisjointWrites(Expanded expanded) {
    Map<String, String> owner = new LinkedHashMap<>();
    for (var entry : expanded.writes().entrySet()) {
      for (String file : entry.getValue()) {
        String previous = owner.putIfAbsent(file, entry.getKey());
        if (previous != null && !previous.equals(entry.getKey()))
          throw new ResponseStatusException(
              HttpStatus.UNPROCESSABLE_ENTITY,
              "写集冲突：" + file + " 同时被 " + previous + " 与 " + entry.getKey() + " 写入。");
      }
    }
  }

  private CandidateRunPlan plan(Draft snapshot, Expanded expanded) {
    var nodes = new ArrayList<CandidateRunPlan.Node>();
    var dependencies = dependencyMap(snapshot);
    for (var node : snapshot.nodes()) {
      var outputs =
          node.outputs().stream()
              .map(
                  path ->
                      new PlanNodeSpec.Output(PlanNodeSpec.Kind.FILE, path, false))
              .toList();
      nodes.add(
          new CandidateRunPlan.Node(
              node.key(),
              node.label(),
              node.semanticRole(),
              definitionRef(node),
              dependencies.getOrDefault(node.key(), List.of()),
              expanded.reads().get(node.key()),
              expanded.writes().get(node.key()),
              outputs,
              List.of()));
    }
    var revisionEdges =
        snapshot.revisionEdges().stream()
            .map(
                edge ->
                    new dev.workbench.framework.workflow.plan.RevisionEdge(
                        edge.reviewer(), edge.target(), edge.maxRevisions()))
            .toList();
    return new CandidateRunPlan(
        1, BlueprintGraph.digest(json, snapshot), nodes, revisionEdges);
  }

  /** 边方向：{@code from -> to} 表示 to 依赖 from。 */
  private Map<String, List<String>> dependencyMap(Draft snapshot) {
    var result = new LinkedHashMap<String, List<String>>();
    for (var edge : snapshot.edges())
      result.computeIfAbsent(edge.to(), key -> new ArrayList<>()).add(edge.from());
    return result;
  }

  private AgentDefinitionRef definitionRef(Node node) {
    String kind = node.agentKind().strip().toLowerCase(Locale.ROOT);
    if ("private".equals(kind)) {
      if (node.definitionVersion() == null)
        throw new ResponseStatusException(
            HttpStatus.UNPROCESSABLE_ENTITY, "私有 Agent 节点必须固定版本：" + node.key());
      return new AgentDefinitionRef(node.definitionId(), node.definitionVersion());
    }
    AgentRole role = AgentRole.valueOf(kind.toUpperCase(Locale.ROOT));
    return definitions.forLegacyRole(role);
  }

  private TaskDefinition task(
      LaunchRequest request,
      Draft snapshot,
      String workspaceId,
      boolean writeScope,
      List<String> effectiveFiles) {
    ModelMode mode =
        ModelMode.fromCode(
            request.modelMode() == null || request.modelMode().isBlank()
                ? "mock"
                : request.modelMode().strip());
    String goal =
        request.goal() == null || request.goal().isBlank()
            ? snapshot.description() == null ? snapshot.name() : snapshot.description()
            : request.goal().strip();
    String connectionId =
        request.modelConnectionId() == null || request.modelConnectionId().isBlank()
            ? null
            : request.modelConnectionId();
    List<String> fileScopes =
        effectiveFiles.isEmpty() ? List.of() : List.copyOf(effectiveFiles);
    return new TaskDefinition(
        UUID.randomUUID(),
        goal,
        Scenario.NORMAL,
        mode,
        workspaceId,
        fileScopes.isEmpty() ? null : fileScopes.getFirst(),
        writeScope,
        null,
        false,
        request.constraints(),
        request.acceptanceCriteria(),
        TaskEntryKind.CODE,
        fileScopes,
        Map.of(),
        Map.of(),
        connectionId,
        dev.workbench.framework.prompt.PromptResourceLoader.ZH_CN);
  }

  /** 工作区归属校验：不属于当前账号一律 404，不泄露存在性。 */
  private String requireOwnedWorkspace(String workspaceId) {
    if (workspaceId == null || workspaceId.isBlank()) return null;
    boolean owned =
        workspaces.listOwned().stream().anyMatch(workspace -> workspace.id().equals(workspaceId));
    if (!owned) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "工作区不存在或无权访问。");
    return workspaceId;
  }

  private String requestDigest(String blueprintId, int version, LaunchRequest request) {
    Map<String, Object> canonical = new LinkedHashMap<>();
    canonical.put("blueprintId", blueprintId);
    canonical.put("version", version);
    canonical.put("workspaceId", request.workspaceId());
    canonical.put("goal", request.goal());
    canonical.put("modelMode", request.modelMode());
    canonical.put("modelConnectionId", request.modelConnectionId());
    canonical.put("constraints", request.constraints());
    canonical.put("acceptanceCriteria", request.acceptanceCriteria());
    return dev.workbench.framework.tool.CanonicalJson.digest(json, canonical);
  }

  private String taskId(String runId) {
    var snapshot = records.runSnapshot(runId);
    return snapshot == null || snapshot.taskId() == null ? null : snapshot.taskId().toString();
  }

  private String scope() {
    return scopes.current().ownerScopeKey();
  }

  static RunLimits defaultLimits() {
    return DEFAULT_LIMITS;
  }

  /** 供测试断言：暴露修订边的目标判定，避免测试重复实现角色规则。 */
  static boolean revisionTargetAllowed(String agentKind) {
    String kind = agentKind == null ? "" : agentKind.strip().toLowerCase(Locale.ROOT);
    return "coder".equals(kind) || "analyst".equals(kind);
  }

  static boolean isReviewer(RevisionEdge edge, Map<String, Node> nodes) {
    var reviewer = nodes.get(edge.reviewer());
    return reviewer != null
        && "reviewer".equals(
            reviewer.agentKind() == null
                ? ""
                : reviewer.agentKind().strip().toLowerCase(Locale.ROOT));
  }
}
