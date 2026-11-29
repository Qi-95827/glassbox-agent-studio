package dev.workbench.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 未认领的真实边：接口必须稳定返回 200 空态，绝不能因 latest=null 抛 NPE。 */
class ExecutionViewControllerEmptyEdgeTest {
  private final ExecutionViewService views = mock(ExecutionViewService.class);
  private final HandoffEdgeProjector projector = mock(HandoffEdgeProjector.class);
  private final ExecutionViewController controller =
      new ExecutionViewController(views, projector);

  @Test
  void unclaimedEdgeReturnsEmptyOccurrencesAndNullLatest() {
    when(projector.occurrences("run-1", "from", "to")).thenReturn(List.of());
    @SuppressWarnings("unchecked")
    var body = (java.util.Map<String, Object>) controller.handoffEdge("run-1", "from", "to", null, null);
    assertTrue(((List<?>) body.get("occurrences")).isEmpty());
    assertTrue(body.containsKey("latest"));
    assertNull(body.get("latest"));
  }

  @Test
  void onlyOneReceiverParameterIsRejected() {
    var error =
        org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class,
            () -> controller.handoffEdge("run-1", "from", "to", "AGENT", null));
    assertEquals("receiverKind 与 receiverId 必须同时提供。", error.getMessage());
  }
}
