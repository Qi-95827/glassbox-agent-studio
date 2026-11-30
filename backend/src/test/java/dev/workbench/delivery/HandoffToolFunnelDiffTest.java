package dev.workbench.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.workbench.delivery.ExecutionViewService.ToolFilterView;
import dev.workbench.delivery.ExecutionViewService.ToolFunnelView;
import dev.workbench.delivery.ExecutionViewService.ToolGrantView;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 双端工具漏斗差异：按同尝试漏斗的授予/过滤列表对照，只列真实变化。 */
class HandoffToolFunnelDiffTest {
  private static ToolFunnelView funnel(
      List<ToolGrantView> granted, List<ToolFilterView> filtered) {
    return new ToolFunnelView("analyst", 1, granted, filtered, 1, List.of());
  }

  @Test
  void grantedVersionChangeAndFilterReasonChangeAreReported() {
    var sender =
        funnel(
            List.of(new ToolGrantView("WORKSPACE_READ", 1), new ToolGrantView("WORKSPACE_WRITE", 2)),
            List.of(new ToolFilterView("MCP", "MCP_TOOLS_DENIED_BY_ROLE")));
    var receiver =
        funnel(
            List.of(new ToolGrantView("WORKSPACE_READ", 1), new ToolGrantView("WORKSPACE_WRITE", 3)),
            List.of(new ToolFilterView("MCP", "NOT_DECLARED_BY_DEFINITION")));
    var diff = HandoffEdgeProjector.diffToolFunnels(sender, receiver);
    assertEquals(2, diff.size());
    var write = diff.stream().filter(row -> "WORKSPACE_WRITE".equals(row.get("tool"))).findFirst().orElseThrow();
    assertEquals("VERSION_CHANGED", write.get("state"));
    assertEquals(2, write.get("senderVersion"));
    assertEquals(3, write.get("receiverVersion"));
    var mcp = diff.stream().filter(row -> "MCP".equals(row.get("tool"))).findFirst().orElseThrow();
    assertEquals("FILTER_REASON_CHANGED", mcp.get("state"));
    assertEquals("MCP_TOOLS_DENIED_BY_ROLE", mcp.get("senderFilteredReason"));
    assertEquals("NOT_DECLARED_BY_DEFINITION", mcp.get("receiverFilteredReason"));
  }

  @Test
  void addedAndRemovedToolsAreReported() {
    var sender = funnel(List.of(new ToolGrantView("WORKSPACE_SEARCH", 1)), List.of());
    var receiver = funnel(List.of(new ToolGrantView("WORKSPACE_READ", 1)), List.of());
    var diff = HandoffEdgeProjector.diffToolFunnels(sender, receiver);
    assertEquals(2, diff.size());
    assertTrue(
        diff.stream()
            .anyMatch(
                row ->
                    "WORKSPACE_SEARCH".equals(row.get("tool"))
                        && "REMOVED_ON_RECEIVER".equals(row.get("state"))));
    assertTrue(
        diff.stream()
            .anyMatch(
                row ->
                    "WORKSPACE_READ".equals(row.get("tool"))
                        && "ADDED_ON_RECEIVER".equals(row.get("state"))));
    assertTrue(
        HandoffEdgeProjector.diffToolFunnels(null, null).isEmpty(), "两端都缺装配证据时不伪造差异");
  }
}
