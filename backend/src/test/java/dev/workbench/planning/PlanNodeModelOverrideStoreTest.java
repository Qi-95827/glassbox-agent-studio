package dev.workbench.planning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** 节点模型覆盖读取：只认显式写入，空值与非法 JSON 都不静默回退。 */
class PlanNodeModelOverrideStoreTest {
  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private final PlanNodeModelOverrideStore store =
      new PlanNodeModelOverrideStore(jdbc, new ObjectMapper());

  private void rows(List<String> values) {
    when(jdbc.queryForList(anyString(), org.mockito.ArgumentMatchers.eq(String.class), anyString(), anyString()))
        .thenReturn(values);
  }

  @Test
  void readsMockOverride() {
    rows(List.of("{\"mode\":\"mock\",\"connectionId\":null}"));
    var override = store.find("run-1", "node-1").orElseThrow();
    assertEquals("mock", override.mode());
    assertEquals(null, override.connectionId());
  }

  @Test
  void readsUserOverrideWithConnection() {
    rows(List.of("{\"mode\":\"user\",\"connectionId\":\"conn-9\"}"));
    var override = store.find("run-1", "node-1").orElseThrow();
    assertEquals("user", override.mode());
    assertEquals("conn-9", override.connectionId());
  }

  @Test
  void absentOrBlankValueMeansNoOverride() {
    rows(List.of());
    assertTrue(store.find("run-1", "node-1").isEmpty());
    rows(java.util.Arrays.asList((String) null));
    assertTrue(store.find("run-1", "node-1").isEmpty());
    rows(List.of("   "));
    assertTrue(store.find("run-1", "node-1").isEmpty());
  }

  @Test
  void malformedJsonFailsLoudly() {
    rows(List.of("{not-json"));
    assertThrows(IllegalStateException.class, () -> store.find("run-1", "node-1"));
  }
}
