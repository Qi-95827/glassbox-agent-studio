package dev.workbench.framework.workflow.plan;

import dev.workbench.framework.agent.definition.AgentDefinitionRef;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 候选计划物化为运行时的受控图输入。
 *
 * <p>只包含已通过规划校验的节点、依赖、文件子集和产出；模板标识、审批和运行归属由服务端补齐。
 *
 * <p>v2 在 v1 之上显式携带运行范围、尝试上限、节点预算、边契约、来源蓝图与节点模型覆盖；
 * 每新增一个字段都必须同步全部兼容构造器，并保证 v1 构造拒绝携带 v2 字段。
 */
public record CandidateRunPlan(
    int schemaVersion,
    String candidateSha256,
    List<Node> nodes,
    List<RevisionEdge> revisionEdges,
    String scopeType,
    Integer maxAttempts,
    Map<String, NodeBudget> nodeBudgets,
    List<EdgeContract> edgeContracts,
    Source source,
    Map<String, ModelOverride> modelOverrides) {
  private static final Set<String> SCOPES =
      Set.of("TEXT_ONLY", "WORKSPACE_READ_ONLY", "WORKSPACE_WRITE_AUTHORIZED");

  /** 来源蓝图只读引用；只在由蓝图启动的计划出现。 */
  public record Source(String blueprintId, int version, String graphSha256) {
    public Source {
      if (blueprintId == null || blueprintId.isBlank())
        throw new IllegalArgumentException("来源蓝图标识不能为空。");
      if (version < 1) throw new IllegalArgumentException("来源蓝图版本必须为正数。");
      if (graphSha256 == null || !graphSha256.matches("[0-9a-f]{64}"))
        throw new IllegalArgumentException("来源蓝图图摘要无效。");
    }
  }

  /** 节点模型覆盖：{@code mode} 为 mock/deepseek/user，{@code connectionId} 仅 user 模式使用。 */
  public record ModelOverride(String mode, String connectionId) {
    public ModelOverride {
      if (mode == null || mode.isBlank()) throw new IllegalArgumentException("模型覆盖必须声明模式。");
      String normalized = mode.strip().toLowerCase(Locale.ROOT);
      if (!Set.of("mock", "deepseek", "user").contains(normalized))
        throw new IllegalArgumentException("模型覆盖模式只允许 mock、deepseek 或 user。");
      if ("user".equals(normalized) && (connectionId == null || connectionId.isBlank()))
        throw new IllegalArgumentException("user 模式必须指定模型连接。");
      mode = normalized;
      connectionId = connectionId == null || connectionId.isBlank() ? null : connectionId.strip();
    }
  }

  /** 节点级预算覆盖；字段为空表示继承私有 Agent 默认预算或系统默认。 */
  public record NodeBudget(Integer maxModelCalls, Integer maxToolCalls) {
    public NodeBudget {
      if (maxModelCalls != null && (maxModelCalls < 1 || maxModelCalls > 20))
        throw new IllegalArgumentException("节点模型调用上限必须在 1 到 20 之间。");
      if (maxToolCalls != null && (maxToolCalls < 0 || maxToolCalls > 20))
        throw new IllegalArgumentException("节点工具调用上限必须在 0 到 20 之间。");
    }
  }

  /** 边契约：来源节点键、目标节点键与规范化契约 JSON 的摘要。 */
  public record EdgeContract(
      String fromNodeKey, String toNodeKey, String contractJson, String contractSha256) {
    public EdgeContract {
      if (fromNodeKey == null || toNodeKey == null)
        throw new IllegalArgumentException("边契约缺少端点。");
      if (contractSha256 == null || !contractSha256.matches("[0-9a-f]{64}"))
        throw new IllegalArgumentException("边契约摘要无效。");
      contractJson = contractJson == null ? "{}" : contractJson;
    }
  }

  public CandidateRunPlan {
    if (schemaVersion != 1 && schemaVersion != 2)
      throw new IllegalArgumentException("候选运行计划版本或摘要无效。");
    if (candidateSha256 == null || !candidateSha256.matches("[0-9a-f]{64}"))
      throw new IllegalArgumentException("候选运行计划版本或摘要无效。");
    nodes = List.copyOf(nodes);
    revisionEdges = revisionEdges == null ? List.of() : List.copyOf(revisionEdges);
    nodeBudgets = nodeBudgets == null ? Map.of() : Map.copyOf(nodeBudgets);
    edgeContracts = edgeContracts == null ? List.of() : List.copyOf(edgeContracts);
    modelOverrides = modelOverrides == null ? Map.of() : Map.copyOf(modelOverrides);
    if (nodes.isEmpty() || nodes.size() > 8)
      throw new IllegalArgumentException("候选运行计划节点数量无效。");
    if (schemaVersion == 2) {
      // v2 显式携带运行范围与尝试上限：缺省会让蓝图启动退回历史推导，必须在构造期拒绝。
      if (scopeType == null || !SCOPES.contains(scopeType))
        throw new IllegalArgumentException("候选运行计划 v2 必须声明有效范围。");
      if (maxAttempts == null || maxAttempts < 1 || maxAttempts > 2)
        throw new IllegalArgumentException("候选运行计划 v2 的尝试上限必须在 1 到 2 之间。");
    } else if (scopeType != null
        || maxAttempts != null
        || !nodeBudgets.isEmpty()
        || !edgeContracts.isEmpty()
        || source != null
        || !modelOverrides.isEmpty()) {
      throw new IllegalArgumentException("候选运行计划 v1 不得携带 v2 字段。");
    }
    var keys = new java.util.HashSet<String>();
    for (var node : nodes) {
      if (node == null || !keys.add(node.key()))
        throw new IllegalArgumentException("候选运行计划节点键为空或重复。");
      if (!node.readFiles().containsAll(node.writeFiles()))
        throw new IllegalArgumentException("候选运行计划的写入范围必须属于读取范围。");
    }
    for (var node : nodes)
      for (String dependency : node.dependsOn())
        if (!keys.contains(dependency) || dependency.equals(node.key()))
          throw new IllegalArgumentException("候选运行计划依赖无效：" + dependency);
    for (String key : nodeBudgets.keySet())
      if (!keys.contains(key))
        throw new IllegalArgumentException("节点预算引用了不存在的节点：" + key);
    for (String key : modelOverrides.keySet())
      if (!keys.contains(key))
        throw new IllegalArgumentException("节点模型覆盖引用了不存在的节点：" + key);
    var reviewers = new java.util.HashSet<String>();
    for (var edge : revisionEdges) {
      if (edge == null
          || !keys.contains(edge.fromReviewerNodeKey())
          || !keys.contains(edge.toTargetNodeKey()))
        throw new IllegalArgumentException("候选运行计划的反思回边引用了不存在的节点。");
      if (!reviewers.add(edge.fromReviewerNodeKey()))
        throw new IllegalArgumentException("同一审查节点只能声明一条反思回边。");
    }
  }

  /** 兼容没有反思回边的旧候选计划。 */
  public CandidateRunPlan(int schemaVersion, String candidateSha256, List<Node> nodes) {
    this(
        schemaVersion,
        candidateSha256,
        nodes,
        List.of(),
        null,
        null,
        Map.of(),
        List.of(),
        null,
        Map.of());
  }

  /** 兼容 v1 四参构造：不携带任何 v2 字段。 */
  public CandidateRunPlan(
      int schemaVersion,
      String candidateSha256,
      List<Node> nodes,
      List<RevisionEdge> revisionEdges) {
    this(
        schemaVersion,
        candidateSha256,
        nodes,
        revisionEdges,
        null,
        null,
        Map.of(),
        List.of(),
        null,
        Map.of());
  }

  /** 兼容只声明范围与尝试上限的 v2 构造。 */
  public CandidateRunPlan(
      int schemaVersion,
      String candidateSha256,
      List<Node> nodes,
      List<RevisionEdge> revisionEdges,
      String scopeType,
      Integer maxAttempts) {
    this(
        schemaVersion,
        candidateSha256,
        nodes,
        revisionEdges,
        scopeType,
        maxAttempts,
        Map.of(),
        List.of(),
        null,
        Map.of());
  }

  /** 兼容声明预算与边契约的 v2 构造。 */
  public CandidateRunPlan(
      int schemaVersion,
      String candidateSha256,
      List<Node> nodes,
      List<RevisionEdge> revisionEdges,
      String scopeType,
      Integer maxAttempts,
      Map<String, NodeBudget> nodeBudgets,
      List<EdgeContract> edgeContracts) {
    this(
        schemaVersion,
        candidateSha256,
        nodes,
        revisionEdges,
        scopeType,
        maxAttempts,
        nodeBudgets,
        edgeContracts,
        null,
        Map.of());
  }

  /** 兼容声明来源蓝图的 v2 构造。 */
  public CandidateRunPlan(
      int schemaVersion,
      String candidateSha256,
      List<Node> nodes,
      List<RevisionEdge> revisionEdges,
      String scopeType,
      Integer maxAttempts,
      Map<String, NodeBudget> nodeBudgets,
      List<EdgeContract> edgeContracts,
      Source source) {
    this(
        schemaVersion,
        candidateSha256,
        nodes,
        revisionEdges,
        scopeType,
        maxAttempts,
        nodeBudgets,
        edgeContracts,
        source,
        Map.of());
  }

  public record Node(
      String key,
      String title,
      String phase,
      AgentDefinitionRef definition,
      List<String> dependsOn,
      List<String> readFiles,
      List<String> writeFiles,
      List<PlanNodeSpec.Output> outputs,
      List<String> acceptanceCriteria,
      AgentBinding binding) {
    /** 兼容没有私有 Agent 绑定的旧计划构造。 */
    public Node(
        String key,
        String title,
        String phase,
        AgentDefinitionRef definition,
        List<String> dependsOn,
        List<String> readFiles,
        List<String> writeFiles,
        List<PlanNodeSpec.Output> outputs,
        List<String> acceptanceCriteria) {
      this(
          key,
          title,
          phase,
          definition,
          dependsOn,
          readFiles,
          writeFiles,
          outputs,
          acceptanceCriteria,
          null);
    }

    public Node {
      dependsOn = List.copyOf(dependsOn);
      readFiles = List.copyOf(readFiles);
      writeFiles = List.copyOf(writeFiles);
      outputs = List.copyOf(outputs);
      acceptanceCriteria = List.copyOf(acceptanceCriteria);
    }
  }
}
