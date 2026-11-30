package dev.workbench.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.workbench.domain.RunSnapshot;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** 交接边接口的归属守卫：不可读与不存在统一 404，且不得先查询边或摘录。 */
class HandoffEdgeProjectorOwnershipTest {
  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private final dev.workbench.store.HandoffAttributionStore attributions =
      mock(dev.workbench.store.HandoffAttributionStore.class);
  private final dev.workbench.store.RunRecordReadPort runs =
      mock(dev.workbench.store.RunRecordReadPort.class);
  private final dev.workbench.ownership.OwnershipService ownership =
      mock(dev.workbench.ownership.OwnershipService.class);
  private final HandoffEdgeProjector projector =
      new HandoffEdgeProjector(jdbc, attributions, runs, ownership, null);

  @Test
  void foreignRunIsNotFoundBeforeAnyEdgeQuery() {
    var snapshot = mock(RunSnapshot.class);
    when(snapshot.taskId()).thenReturn(UUID.randomUUID());
    when(runs.runSnapshot("foreign-run")).thenReturn(snapshot);
    when(ownership.canReadTask(anyString())).thenReturn(false);

    var error =
        assertThrows(
            ResponseStatusException.class,
            () -> projector.occurrences("foreign-run", "from", "to"));
    assertEquals(404, error.getStatusCode().value());
    verify(jdbc, never())
        .queryForObject(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.<Class<Integer>>any(), org.mockito.ArgumentMatchers.any(Object[].class));
  }

  @Test
  void missingRunIsNotFound() {
    when(runs.runSnapshot("gone")).thenThrow(new EmptyResultDataAccessException(1));
    var error =
        assertThrows(
            ResponseStatusException.class, () -> projector.occurrences("gone", "from", "to"));
    assertEquals(404, error.getStatusCode().value());
  }

  @Test
  void nonDependencyNodePairIsNotFoundEvenWhenBothNodesExist() {
    var snapshot = mock(RunSnapshot.class);
    when(snapshot.taskId()).thenReturn(UUID.randomUUID());
    when(runs.runSnapshot("run-1")).thenReturn(snapshot);
    when(ownership.canReadTask(anyString())).thenReturn(true);
    when(jdbc.queryForObject(
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.<Class<Integer>>any(),
            org.mockito.ArgumentMatchers.any(Object[].class)))
        .thenReturn(0);

    var error =
        assertThrows(
            ResponseStatusException.class,
            () -> projector.occurrences("run-1", "a", "b"));
    assertEquals(404, error.getStatusCode().value());
  }
}
