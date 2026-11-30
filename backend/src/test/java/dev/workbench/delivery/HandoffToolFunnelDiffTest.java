package dev.workbench.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 双端工具漏斗差异：只列变化项，相同授予不灌水。 */
class HandoffToolFunnelDiffTest {
  @Test
  void onlyChangedToolsAreReported() {
    var sender = Map.<String, Object>of("WORKSPACE_READ", 1, "WORKSPACE_WRITE", 2);
    var receiver = Map.<String, Object>of("WORKSPACE_READ", 1, "WORKSPACE_WRITE", 3, "MCP", 1);
    var diff = HandoffEdgeProjector.diffToolGrants(sender, receiver);
    assertEquals(2, diff.size());
    assertEquals("MCP", diff.get(0).get("tool"));
    assertEquals("ADDED_ON_RECEIVER", diff.get(0).get("state"));
    assertEquals("WORKSPACE_WRITE", diff.get(1).get("tool"));
    assertEquals("VERSION_CHANGED", diff.get(1).get("state"));
    assertEquals(2, diff.get(1).get("senderVersion"));
    assertEquals(3, diff.get(1).get("receiverVersion"));
  }

  @Test
  void removedToolIsReported() {
    var diff =
        HandoffEdgeProjector.diffToolGrants(
            Map.of("WORKSPACE_SEARCH", 1), Map.of());
    assertEquals(1, diff.size());
    assertEquals("REMOVED_ON_RECEIVER", diff.getFirst().get("state"));
    assertTrue(HandoffEdgeProjector.diffToolGrants(Map.of(), Map.of()).isEmpty());
  }
}
