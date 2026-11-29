package dev.workbench.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.studio.BlueprintModels.Budget;
import dev.workbench.studio.BlueprintModels.Draft;
import dev.workbench.studio.BlueprintModels.Edge;
import dev.workbench.studio.BlueprintModels.HandoffContract;
import dev.workbench.studio.BlueprintModels.Node;
import dev.workbench.studio.BlueprintModels.RevisionEdge;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 蓝图结构规则：节点上限、写节点独立审查、反思回边与断点归一。 */
class BlueprintGraphTest {
  private final ObjectMapper json = new ObjectMapper();

  private static Node node(
      String key, String role, String kind, List<String> reads, List<String> writes) {
    return new Node(
        key,
        "节点 " + key,
        role,
        kind,
        kind.equals("private") ? "pa-demo" : "builtin-" + kind,
        kind.equals("private") ? 1 : null,
        reads,
        writes,
        List.of(),
        new Budget(4, 2),
        null,
        false,
        0,
        0);
  }

  private static Draft draft(List<Node> nodes, List<Edge> edges, List<RevisionEdge> revisions) {
    return new Draft(
        "示例蓝图",
        "用于测试",
        "WORKSPACE_WRITE_AUTHORIZED",
        2,
        nodes,
        edges,
        revisions);
  }

  @Test
  void writeNodeRequiresIndependentReviewer() {
    var withoutReviewer =
        draft(
            List.of(
                node("code", "WORKER", "coder", List.of("src/a.ts"), List.of("src/a.ts")),
                node("review", "REVIEWER", "reviewer", List.of(), List.of())),
            List.of(
                new Edge("code", "review", new HandoffContract(List.of("src/a.ts"), "复核"), false)),
            List.of());
    assertTrue(BlueprintGraph.validate(withoutReviewer).isEmpty(), "有下游审查且审查无读权时应通过");

    var reviewerReads =
        draft(
            List.of(
                node("code", "WORKER", "coder", List.of("src/a.ts"), List.of("src/a.ts")),
                node("review", "REVIEWER", "reviewer", List.of("src/a.ts"), List.of())),
            List.of(
                new Edge("code", "review", new HandoffContract(List.of(), null), false)),
            List.of());
    assertTrue(
        BlueprintGraph.validate(reviewerReads).contains("NODE_WRITE_REQUIRES_INDEPENDENT_REVIEW:code"),
        "审查节点带读取权限时不满足独立审查，必须报错");

    var noReviewer =
        draft(
            List.of(node("code", "WORKER", "coder", List.of("src/a.ts"), List.of("src/a.ts"))),
            List.of(),
            List.of());
    assertTrue(
        BlueprintGraph.validate(noReviewer).contains("NODE_WRITE_REQUIRES_INDEPENDENT_REVIEW:code"));
  }

  @Test
  void nodeAndAttemptLimitsAreEnforced() {
    var tooMany = new java.util.ArrayList<Node>();
    for (int index = 0; index < 9; index++)
      tooMany.add(node("n" + index, "WORKER", "analyst", List.of(), List.of()));
    var errors =
        BlueprintGraph.validate(
            new Draft("蓝", null, "TEXT_ONLY", 3, tooMany, List.of(), List.of()));
    assertTrue(errors.contains("NODE_COUNT_OUT_OF_RANGE"));
    assertTrue(errors.contains("MAX_ATTEMPTS_OUT_OF_RANGE"));
  }

  @Test
  void textOnlyScopeCannotDeclareWritePatterns() {
    var errors =
        BlueprintGraph.validate(
            new Draft(
                "纯文本",
                null,
                "TEXT_ONLY",
                1,
                List.of(node("a", "WORKER", "analyst", List.of("src/a.ts"), List.of("src/a.ts"))),
                List.of(),
                List.of()));
    assertTrue(errors.contains("TEXT_ONLY_CANNOT_WRITE:a"));
  }

  @Test
  void revisionEdgesMustBeDirectAndReviewerDriven() {
    var nodes =
        List.of(
            node("code", "WORKER", "coder", List.of(), List.of()),
            node("review", "REVIEWER", "reviewer", List.of(), List.of()),
            node("other", "WORKER", "analyst", List.of(), List.of()));

    // 评审探针：主依赖 analyze→review，回边 review→analyze 必须合法（审查打回直接上游）。
    var valid =
        draft(
            List.of(
                node("analyze", "WORKER", "analyst", List.of(), List.of()),
                node("review", "REVIEWER", "reviewer", List.of(), List.of())),
            List.of(new Edge("analyze", "review", null, false)),
            List.of(new RevisionEdge("review", "analyze", 2)));
    assertTrue(BlueprintGraph.validate(valid).isEmpty(), BlueprintGraph.validate(valid).toString());

    // 缺少「上游→审查者」的直接依赖时，回边必须被拒绝。
    var notDirect =
        draft(
            nodes,
            List.of(new Edge("code", "review", null, false)),
            List.of(new RevisionEdge("review", "other", 2)));
    assertTrue(
        BlueprintGraph.validate(notDirect).contains("REVISION_EDGE_NOT_DIRECT:review->other"));

    // 只有回边自身方向（review→other）而没有 other→review 时同样拒绝。
    var reversedOnly =
        draft(
            nodes,
            List.of(new Edge("review", "other", null, false)),
            List.of(new RevisionEdge("review", "other", 2)));
    assertTrue(
        BlueprintGraph.validate(reversedOnly).contains("REVISION_EDGE_NOT_DIRECT:review->other"));

    var wrongReviewer =
        draft(
            nodes,
            List.of(new Edge("code", "review", null, false)),
            List.of(new RevisionEdge("code", "code", 2)));
    var errors = BlueprintGraph.validate(wrongReviewer);
    assertTrue(errors.contains("REVISION_EDGE_REVIEWER_NOT_REVIEWER:code"));
    assertFalse(errors.contains("REVISION_EDGE_COUNT_OUT_OF_RANGE:code"));
  }

  @Test
  void cycleIsRejectedAndNormalizationAssignsReceiverBreakpoint() {
    var cyclic =
        draft(
            List.of(
                node("a", "WORKER", "analyst", List.of(), List.of()),
                node("b", "WORKER", "analyst", List.of(), List.of())),
            List.of(new Edge("a", "b", null, false), new Edge("b", "a", null, false)),
            List.of());
    assertTrue(BlueprintGraph.validate(cyclic).contains("GRAPH_HAS_CYCLE"));

    var single =
        draft(
            List.of(
                node("a", "WORKER", "analyst", List.of(), List.of()),
                node("b", "REVIEWER", "reviewer", List.of(), List.of())),
            List.of(new Edge("a", "b", null, true)),
            List.of());
    var normalized = BlueprintGraph.withNormalizedBreakpoints(single);
    var receiver =
        normalized.nodes().stream().filter(item -> item.key().equals("b")).findFirst().orElseThrow();
    assertTrue(receiver.breakpointBefore(), "边断点必须归一为接收节点的 breakpointBefore");
  }

  @Test
  void digestIsStableAcrossNodeOrdering() {
    var first =
        draft(
            List.of(
                node("a", "WORKER", "analyst", List.of(), List.of()),
                node("b", "REVIEWER", "reviewer", List.of(), List.of())),
            List.of(new Edge("a", "b", null, false)),
            List.of());
    var reordered =
        draft(
            List.of(
                node("b", "REVIEWER", "reviewer", List.of(), List.of()),
                node("a", "WORKER", "analyst", List.of(), List.of())),
            List.of(new Edge("a", "b", null, false)),
            List.of());
    assertEquals(
        BlueprintGraph.normalize(json, first).digest(),
        BlueprintGraph.normalize(json, reordered).digest(),
        "节点顺序不应影响规范摘要");
  }
}
