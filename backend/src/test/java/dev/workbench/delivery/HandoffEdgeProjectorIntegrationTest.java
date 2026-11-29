package dev.workbench.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.workbench.app.WorkbenchApplication;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.server.ResponseStatusException;

/** 交接边接口的归属与参数守卫：跨运行 404、成对参数 400、非法接收类型 400。 */
@SpringBootTest(
    classes = WorkbenchApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:handoff_edge_flow;DB_CLOSE_DELAY=-1",
      "workbench.workspace-root=${java.io.tmpdir}/agent-workbench-handoff-edge"
    })
class HandoffEdgeProjectorIntegrationTest {
  @Autowired private HandoffEdgeProjector projector;
  @Autowired private ExecutionViewController controller;

  @Test
  void unknownEdgeIsNotFoundRatherThanEmpty() {
    var error =
        assertThrows(
            ResponseStatusException.class,
            () ->
                projector.occurrences(
                    UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(),
                    UUID.randomUUID().toString()));
    assertEquals(404, error.getStatusCode().value());
  }

  @Test
  void receiverKindAndIdMustBePaired() {
    var runId = UUID.randomUUID().toString();
    var from = UUID.randomUUID().toString();
    var to = UUID.randomUUID().toString();
    var missingId =
        assertThrows(
            IllegalArgumentException.class,
            () -> controller.handoffEdge(runId, from, to, "AGENT", null));
    assertTrue(missingId.getMessage().contains("receiverKind"));
    var missingKind =
        assertThrows(
            IllegalArgumentException.class,
            () -> controller.handoffEdge(runId, from, to, null, "attempt-1"));
    assertTrue(missingKind.getMessage().contains("receiverKind"));
  }

  @Test
  void unsupportedReceiverKindIsBadRequest() {
    var error =
        assertThrows(
            ResponseStatusException.class, () -> HandoffEdgeProjector.normalizeKind("TOOL"));
    assertEquals(400, error.getStatusCode().value());
    assertEquals("AGENT", HandoffEdgeProjector.normalizeKind("agent"));
    assertEquals("SYSTEM_CHECK", HandoffEdgeProjector.normalizeKind("system_check"));
  }
}
