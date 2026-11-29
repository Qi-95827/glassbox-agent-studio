package dev.workbench.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.framework.tool.CanonicalJson;
import dev.workbench.studio.BlueprintModels.Draft;
import dev.workbench.studio.BlueprintModels.Edge;
import dev.workbench.studio.BlueprintModels.Node;
import dev.workbench.studio.BlueprintModels.RevisionEdge;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 蓝图结构校验与规范摘要。
 *
 * <p>规则与设计表 2 逐条对应：节点 1..8、{@code maxAttempts ∈ [1,2]】、反思回边 1..3、写入节点必须有直接下游
 * 且无读取权限的独立审查节点。校验只做结构与角色语义判断，不访问工作区——路径展开与写集互斥在启动阶段完成。
 */
final class BlueprintGraph {
  static final Set<String> SCOPES =
      Set.of("TEXT_ONLY", "WORKSPACE_READ_ONLY", "WORKSPACE_WRITE_AUTHORIZED");
  static final Set<String> SEMANTIC_ROLES = Set.of("COORDINATOR", "WORKER", "REVIEWER");
  static final Set<String> AGENT_KINDS = Set.of("analyst", "coder", "reviewer", "private");
  private static final int MAX_NODES = 8;
  private static final int MAX_REVISIONS = 3;

  private BlueprintGraph() {}

  /** 归一化后的图：节点按 key 排序、边与回边按稳定顺序排列。 */
  record Normalized(Draft draft, String digest) {}

  /** 只跑结构规则；返回的错误码是稳定英文标识，展示文案由前端本地化。 */
  static List<String> validate(Draft draft) {
    var errors = new ArrayList<String>();
    if (draft == null) {
      errors.add("DRAFT_REQUIRED");
      return errors;
    }
    if (draft.name() == null || draft.name().isBlank() || draft.name().strip().length() > 120)
      errors.add("NAME_INVALID");
    if (draft.description() != null && draft.description().strip().length() > 500)
      errors.add("DESCRIPTION_TOO_LONG");
    String scope = normalizedScope(draft.requiredScope());
    if (scope == null) errors.add("SCOPE_INVALID");
    int attempts = draft.maxAttempts() == null ? 2 : draft.maxAttempts();
    if (attempts < 1 || attempts > 2) errors.add("MAX_ATTEMPTS_OUT_OF_RANGE");
    var nodes = draft.nodes();
    if (nodes.size() < 1 || nodes.size() > MAX_NODES) errors.add("NODE_COUNT_OUT_OF_RANGE");
    var byKey = new LinkedHashMap<String, Node>();
    for (var node : nodes) {
      if (node == null || node.key() == null || !node.key().matches("[a-z0-9_-]{1,64}")) {
        errors.add("NODE_KEY_INVALID");
        continue;
      }
      if (byKey.putIfAbsent(node.key(), node) != null) errors.add("NODE_KEY_DUPLICATE:" + node.key());
      if (node.label() == null || node.label().isBlank() || node.label().strip().length() > 120)
        errors.add("NODE_LABEL_INVALID:" + node.key());
      if (node.semanticRole() == null
          || !SEMANTIC_ROLES.contains(node.semanticRole().strip().toUpperCase(Locale.ROOT)))
        errors.add("NODE_SEMANTIC_ROLE_INVALID:" + node.key());
      String kind = node.agentKind() == null ? "" : node.agentKind().strip().toLowerCase(Locale.ROOT);
      if (!AGENT_KINDS.contains(kind)) errors.add("NODE_AGENT_KIND_INVALID:" + node.key());
      if (!"private".equals(kind)
          && (node.definitionId() == null || node.definitionId().isBlank()))
        errors.add("NODE_DEFINITION_MISSING:" + node.key());
      if (node.readPatterns().size() > 20 || node.writePatterns().size() > 20)
        errors.add("NODE_PATTERN_LIMIT_EXCEEDED:" + node.key());
      if (!node.writePatterns().isEmpty() && node.readPatterns().isEmpty())
        errors.add("NODE_WRITE_WITHOUT_READ:" + node.key());
      if ("TEXT_ONLY".equals(scope) && !node.writePatterns().isEmpty())
        errors.add("TEXT_ONLY_CANNOT_WRITE:" + node.key());
      var budget = node.budget();
      if (budget != null) {
        if (budget.maxModelCalls() != null
            && (budget.maxModelCalls() < 1 || budget.maxModelCalls() > 20))
          errors.add("NODE_MODEL_BUDGET_OUT_OF_RANGE:" + node.key());
        if (budget.maxToolCalls() != null
            && (budget.maxToolCalls() < 0 || budget.maxToolCalls() > 20))
          errors.add("NODE_TOOL_BUDGET_OUT_OF_RANGE:" + node.key());
      }
    }
    var edges = new LinkedHashSet<String>();
    for (var edge : draft.edges()) {
      if (edge == null || edge.from() == null || edge.to() == null) {
        errors.add("EDGE_MISSING_ENDPOINT");
        continue;
      }
      if (!byKey.containsKey(edge.from()) || !byKey.containsKey(edge.to()))
        errors.add("EDGE_UNKNOWN_NODE:" + edge.from() + "->" + edge.to());
      if (edge.from().equals(edge.to())) errors.add("EDGE_SELF_LOOP:" + edge.from());
      if (!edges.add(edge.from() + "->" + edge.to()))
        errors.add("EDGE_DUPLICATE:" + edge.from() + "->" + edge.to());
    }
    errors.addAll(cycleErrors(byKey.keySet(), draft.edges()));
    // 写入节点必须有直接下游、且不读取工作区的独立审查节点。
    for (var node : byKey.values()) {
      if (node.writePatterns().isEmpty()) continue;
      boolean reviewed =
          draft.edges().stream()
              .filter(edge -> edge != null && node.key().equals(edge.from()))
              .map(edge -> byKey.get(edge.to()))
              .filter(target -> target != null)
              .anyMatch(
                  target ->
                      "reviewer".equals(
                              target.agentKind() == null
                                  ? ""
                                  : target.agentKind().strip().toLowerCase(Locale.ROOT))
                          && target.readPatterns().isEmpty());
      if (!reviewed) errors.add("NODE_WRITE_REQUIRES_INDEPENDENT_REVIEW:" + node.key());
    }
    var reviewers = new HashSet<String>();
    for (var edge : draft.revisionEdges()) {
      if (edge == null) {
        errors.add("REVISION_EDGE_REQUIRED");
        continue;
      }
      var reviewer = byKey.get(edge.reviewer());
      var target = byKey.get(edge.target());
      if (reviewer == null || target == null) {
        errors.add("REVISION_EDGE_UNKNOWN_NODE:" + edge.reviewer() + "->" + edge.target());
        continue;
      }
      if (!"reviewer"
          .equals(
              reviewer.agentKind() == null
                  ? ""
                  : reviewer.agentKind().strip().toLowerCase(Locale.ROOT)))
        errors.add("REVISION_EDGE_REVIEWER_NOT_REVIEWER:" + edge.reviewer());
      String targetKind =
          target.agentKind() == null ? "" : target.agentKind().strip().toLowerCase(Locale.ROOT);
      if (!targetKind.equals("coder") && !targetKind.equals("analyst"))
        errors.add("REVISION_EDGE_TARGET_NOT_WRITABLE:" + edge.target());
      // 反思回边 reviewer→target 是「审查不通过打回上游」；其合法前提是普通依赖 target→reviewer
      // （上游产出交给审查者）。这里必须查 target→reviewer，而不是回边自身方向。
      if (!edges.contains(edge.target() + "->" + edge.reviewer()))
        errors.add("REVISION_EDGE_NOT_DIRECT:" + edge.reviewer() + "->" + edge.target());
      if (edge.maxRevisions() < 1 || edge.maxRevisions() > MAX_REVISIONS)
        errors.add("REVISION_EDGE_COUNT_OUT_OF_RANGE:" + edge.reviewer());
      if (!reviewers.add(edge.reviewer()))
        errors.add("REVISION_EDGE_DUPLICATE_REVIEWER:" + edge.reviewer());
    }
    return List.copyOf(new LinkedHashSet<>(errors));
  }

  /** 归一化并计算规范摘要：节点按 key、边按 (from,to)、回边按 reviewer 排序后再序列化。 */
  static Normalized normalize(ObjectMapper json, Draft draft) {
    var nodes = new ArrayList<>(draft.nodes());
    nodes.sort((left, right) -> left.key().compareTo(right.key()));
    var edges = new ArrayList<>(draft.edges());
    edges.sort(
        (left, right) -> {
          int byFrom = left.from().compareTo(right.from());
          return byFrom != 0 ? byFrom : left.to().compareTo(right.to());
        });
    var revisions = new ArrayList<>(draft.revisionEdges());
    revisions.sort((left, right) -> left.reviewer().compareTo(right.reviewer()));
    var normalized =
        new Draft(
            draft.name() == null ? null : draft.name().strip(),
            draft.description() == null ? null : draft.description().strip(),
            normalizedScope(draft.requiredScope()),
            draft.maxAttempts() == null ? 2 : draft.maxAttempts(),
            nodes,
            edges,
            revisions);
    return new Normalized(normalized, digest(json, normalized));
  }

  static String digest(ObjectMapper json, Draft draft) {
    JsonNode node = json.valueToTree(draft);
    return CanonicalJson.sha256(CanonicalJson.canonical(json, node));
  }

  /** 把存储的 JSON 读回草稿；失败即视为损坏，抛 {@link IllegalStateException}。 */
  static Draft read(ObjectMapper json, String text) {
    try {
      return json.readValue(text, Draft.class);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("蓝图草稿 JSON 无法解析。", e);
    }
  }

  static String write(ObjectMapper json, Draft draft) {
    try {
      return json.writeValueAsString(draft);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("蓝图草稿无法序列化。", e);
    }
  }

  static String normalizedScope(String scope) {
    if (scope == null || scope.isBlank()) return "WORKSPACE_READ_ONLY";
    String value = scope.strip().toUpperCase(Locale.ROOT);
    return SCOPES.contains(value) ? value : null;
  }

  /** 有向图环检测；未知节点已在别处报错，这里只做闭合集合内的拓扑检查。 */
  private static List<String> cycleErrors(Set<String> keys, List<Edge> edges) {
    Map<String, Integer> indegree = new LinkedHashMap<>();
    Map<String, List<String>> outgoing = new LinkedHashMap<>();
    for (String key : keys) {
      indegree.put(key, 0);
      outgoing.put(key, new ArrayList<>());
    }
    for (var edge : edges) {
      if (edge == null || !keys.contains(edge.from()) || !keys.contains(edge.to())) continue;
      if (edge.from().equals(edge.to())) continue;
      outgoing.get(edge.from()).add(edge.to());
      indegree.merge(edge.to(), 1, Integer::sum);
    }
    var queue = new ArrayList<String>();
    indegree.forEach((key, value) -> {
      if (value == 0) queue.add(key);
    });
    int visited = 0;
    while (!queue.isEmpty()) {
      String current = queue.removeLast();
      visited++;
      for (String next : outgoing.getOrDefault(current, List.of()))
        if (indegree.merge(next, -1, Integer::sum) == 0) queue.add(next);
    }
    return visited == keys.size() ? List.of() : List.of("GRAPH_HAS_CYCLE");
  }

  /** 复制一份带归一化断点的草稿：边断点显式归一为接收节点的 {@code breakpointBefore}。 */
  static Draft withNormalizedBreakpoints(Draft draft) {
    var flagged = new HashSet<String>();
    for (var edge : draft.edges()) if (edge != null && edge.breakpointOnHandoff()) flagged.add(edge.to());
    var nodes = new ArrayList<Node>();
    for (var node : draft.nodes()) {
      boolean breakpoint = node.breakpointBefore() || flagged.contains(node.key());
      nodes.add(
          new Node(
              node.key(),
              node.label(),
              node.semanticRole(),
              node.agentKind(),
              node.definitionId(),
              node.definitionVersion(),
              node.readPatterns(),
              node.writePatterns(),
              node.outputs(),
              node.budget(),
              node.modelOverride(),
              breakpoint,
              node.posX(),
              node.posY()));
    }
    return new Draft(
        draft.name(),
        draft.description(),
        draft.requiredScope(),
        draft.maxAttempts(),
        nodes,
        draft.edges(),
        draft.revisionEdges());
  }

  /** 仅用于测试与诊断：返回节点 key 集合。 */
  static Set<String> keys(Draft draft) {
    var keys = new LinkedHashSet<String>();
    for (var node : draft.nodes()) if (node != null && node.key() != null) keys.add(node.key());
    return keys;
  }
}
