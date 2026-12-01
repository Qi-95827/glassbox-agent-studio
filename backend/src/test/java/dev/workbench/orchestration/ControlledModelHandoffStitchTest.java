package dev.workbench.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.workbench.domain.AgentRole;
import dev.workbench.domain.ModelMode;
import dev.workbench.domain.RunLimits;
import dev.workbench.domain.ToolKind;
import dev.workbench.framework.agent.assembly.AgentAssemblySnapshot;
import dev.workbench.framework.agent.definition.AgentDefinitionRef;
import dev.workbench.framework.control.AgentBudgetPolicy;
import dev.workbench.framework.control.RunControl;
import dev.workbench.framework.model.AgentModelRegistry.ModelReference;
import dev.workbench.infrastructure.agentscope.ControlledModel;
import dev.workbench.store.AgentAssemblyRecordService;
import dev.workbench.store.HandoffAttributionStore;
import dev.workbench.store.RunEvidenceRecordService;
import dev.workbench.store.RunStateStore;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import reactor.core.publisher.Flux;

/**
 * 生产链路端到端探针：ControlledModel -> ControlledAgentRuntime -> HandoffAttributionStore。
 *
 * <p>锁住两段不完整 Msg（Msg 1 在 {@code "result":} 处截断，Msg 2 以 47 字符字符串接续）绝不会在交付层
 * 被拼成合法 JSON 而产生跨消息误归因。
 */
class ControlledModelHandoffStitchTest {

  private static JdbcTemplate inMemoryH2(String dbName) {
    var ds =
        new SingleConnectionDataSource(
            "jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1", "sa", "", true);
    var jdbc = new JdbcTemplate(ds);
    jdbc.execute(
        "create table workflow_attempts ("
            + "id varchar(64) primary key, "
            + "agent_id varchar(64) not null)");
    jdbc.execute(
        "create table workflow_handoff_context_attributions ("
            + "receiver_attempt_id varchar(64) not null, "
            + "dependency_node_id varchar(64) not null, "
            + "run_id varchar(64) not null, "
            + "model_call_id varchar(64), "
            + "attribution_status varchar(40) not null, "
            + "raw_chars int not null, "
            + "injected_chars int not null, "
            + "estimated_tokens int, "
            + "excerpt_preview varchar(400), "
            + "created_at varchar(64) not null, "
            + "updated_at varchar(64) not null, "
            + "primary key (receiver_attempt_id, dependency_node_id))");
    return jdbc;
  }

  private static Model okModel() {
    return new Model() {
      @Override
      public Flux<ChatResponse> stream(
          List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        return Flux.just(
            ChatResponse.builder()
                .content(List.of(TextBlock.builder().text("done").build()))
                .usage(ChatUsage.builder().inputTokens(10).outputTokens(3).build())
                .build());
      }

      @Override
      public String getModelName() {
        return "stitch-probe-stub";
      }

      @Override
      public int getContextWindowSize() {
        return 0;
      }
    };
  }

  private static ControlledAgentRuntime runtime(
      String runId,
      String agentId,
      UUID callId,
      HandoffAttributionStore attributions,
      Map<String, String> handoffTexts) {
    var control = mock(RunControl.class);
    var policy =
        new AgentBudgetPolicy(
            1, new RunLimits(4, 2, 2, null, null, 30, null, null), null, Map.of(), null);
    when(control.budgetPolicy(AgentRole.REVIEWER, null)).thenReturn(policy);
    when(control.currentModelCallId(agentId)).thenReturn(callId);
    when(control.lastModelCallId(agentId)).thenReturn(callId);

    var evidence = mock(RunEvidenceRecordService.class);
    when(evidence.eventRefForAgent(runId, agentId))
        .thenReturn(dev.workbench.domain.EventRef.empty());

    var runtime =
        new ControlledAgentRuntime(
            runId,
            agentId,
            control,
            mock(AgentAssemblyRecordService.class),
            mock(RunStateStore.class),
            evidence,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            attributions,
            handoffTexts);
    runtime.assemblyResolved(
        new AgentAssemblySnapshot.Components(
            new AgentDefinitionRef("reviewer", 1),
            "a".repeat(64),
            new ModelReference(ModelMode.MOCK, "mock", 1),
            20,
            1,
            List.of(),
            Map.of(ToolKind.WORKSPACE_READ, 1),
            new AgentAssemblySnapshot.Authorization(
                1, AgentRole.REVIEWER, 1, "workspace", 1, "b".repeat(64), false),
            new AgentAssemblySnapshot.Input("c".repeat(64), List.of())));
    return runtime;
  }

  @Test
  void twoMessagesSplitAtResultColonRecordZeroInjectedCharsInDatabase() {
    var jdbc = inMemoryH2("stitch_probe_split_" + UUID.randomUUID().toString().replace("-", ""));
    var attributions = new HandoffAttributionStore(jdbc);
    String runId = "run-stitch";
    String attemptId = "attempt-stitch";
    String agentId = "agent-stitch";
    UUID callId = UUID.randomUUID();
    String full47 = "B".repeat(47);

    jdbc.update("insert into workflow_attempts(id, agent_id) values (?, ?)", attemptId, agentId);
    attributions.accept(attemptId, "node-b", runId, full47.length(), full47);

    var rt = runtime(runId, agentId, callId, attributions, Map.of("node-b", full47));
    var controlled =
        new ControlledModel(okModel(), ModelMode.MOCK, rt, new AtomicReference<RuntimeException>());

    String msg1 = "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":";
    String msg2 = "\"" + full47 + "\"}]}";
    controlled
        .stream(
            List.of(Msg.builder().textContent(msg1).build(), Msg.builder().textContent(msg2).build()),
            List.of(),
            null)
        .blockLast();

    var row = attributions.attribution(attemptId, "node-b").orElseThrow();
    assertEquals(callId.toString(), row.modelCallId());
    assertEquals("DROPPED_BY_COMPACTION", row.status(), "跨两条 Msg 拼接出的 JSON 不得计为注入");
    assertEquals(0, row.injectedChars(), "Msg 1 中 node-b 实际保留字符为 0，绝不得借用 Msg 2 的 47 字符");
    assertEquals(0, row.estimatedTokens());
  }

  @Test
  void validStepInputMessageAlongsideSystemMessageRecordsFullInjection() {
    var jdbc = inMemoryH2("stitch_probe_full_" + UUID.randomUUID().toString().replace("-", ""));
    var attributions = new HandoffAttributionStore(jdbc);
    String runId = "run-full";
    String attemptId = "attempt-full";
    String agentId = "agent-full";
    UUID callId = UUID.randomUUID();
    String full47 = "B".repeat(47);

    jdbc.update("insert into workflow_attempts(id, agent_id) values (?, ?)", attemptId, agentId);
    attributions.accept(attemptId, "node-b", runId, full47.length(), full47);

    var rt = runtime(runId, agentId, callId, attributions, Map.of("node-b", full47));
    var controlled =
        new ControlledModel(okModel(), ModelMode.MOCK, rt, new AtomicReference<RuntimeException>());

    String systemMsg = "你是独立审查 Agent。\n请核查上游产出。";
    String stepInputMsg =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\"" + full47 + "\"}]}";
    controlled
        .stream(
            List.of(
                Msg.builder().textContent(systemMsg).build(),
                Msg.builder().textContent(stepInputMsg).build()),
            List.of(),
            null)
        .blockLast();

    var row = attributions.attribution(attemptId, "node-b").orElseThrow();
    assertEquals(callId.toString(), row.modelCallId());
    assertEquals("INJECTED_FULL", row.status());
    assertEquals(47, row.injectedChars());
  }

  @Test
  void rawHighSurrogateSplitRecordsDroppedWhileCompleteEmojiRecordsCompactedInDatabase()
      throws Exception {
    String emoji = "\uD83D\uDE00";
    String full = "A".repeat(23) + emoji + "Z".repeat(50);
    var dep = new java.util.LinkedHashMap<String, Object>();
    dep.put("dependencyNodeId", "node-b");
    dep.put("result", full);
    String serialized =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .writeValueAsString(Map.of("dependencies", List.of(dep)));
    int highSurrogateIndex = serialized.indexOf(emoji.charAt(0));
    // 反例：恰好截断在 Jackson 原始 UTF-16 高、低代理项之间（仅 23 个完整字符 + 孤立高代理项）。
    String splitBetweenSurrogates = serialized.substring(0, highSurrogateIndex + 1);
    // 正对照：保留完整原始 emoji（23 + 2 = 25 个 UTF-16 码元）后截断。
    String completeEmojiPrefix = serialized.substring(0, highSurrogateIndex + 2);

    // 1. 反例落库 H2 验证：绝不能把半个 emoji 凑成第 24 字符。
    var splitJdbc = inMemoryH2("surrogate_split_" + UUID.randomUUID().toString().replace("-", ""));
    var splitStore = new HandoffAttributionStore(splitJdbc);
    UUID splitCallId = UUID.randomUUID();
    splitJdbc.update(
        "insert into workflow_attempts(id, agent_id) values (?, ?)", "attempt-split", "agent-split");
    splitStore.accept("attempt-split", "node-b", "run-split", full.length(), full);
    var splitRuntime =
        runtime("run-split", "agent-split", splitCallId, splitStore, Map.of("node-b", full));
    new ControlledModel(
            okModel(), ModelMode.MOCK, splitRuntime, new AtomicReference<RuntimeException>())
        .stream(List.of(Msg.builder().textContent(splitBetweenSurrogates).build()), List.of(), null)
        .blockLast();

    var splitRow = splitStore.attribution("attempt-split", "node-b").orElseThrow();
    assertEquals(splitCallId.toString(), splitRow.modelCallId());
    assertEquals("DROPPED_BY_COMPACTION", splitRow.status(), "截断在原始高/低代理项之间必须停计并判丢弃");
    assertEquals(0, splitRow.injectedChars(), "原始孤立高代理项不得凑成第 24 个字符");
    assertEquals(0, splitRow.estimatedTokens());

    // 2. 正对照落库 H2 验证：保留完整 emoji 计为 INJECTED_COMPACTED / 25。
    var fullEmojiJdbc =
        inMemoryH2("surrogate_complete_" + UUID.randomUUID().toString().replace("-", ""));
    var fullEmojiStore = new HandoffAttributionStore(fullEmojiJdbc);
    UUID fullEmojiCallId = UUID.randomUUID();
    fullEmojiJdbc.update(
        "insert into workflow_attempts(id, agent_id) values (?, ?)",
        "attempt-complete",
        "agent-complete");
    fullEmojiStore.accept("attempt-complete", "node-b", "run-complete", full.length(), full);
    var fullEmojiRuntime =
        runtime(
            "run-complete",
            "agent-complete",
            fullEmojiCallId,
            fullEmojiStore,
            Map.of("node-b", full));
    new ControlledModel(
            okModel(), ModelMode.MOCK, fullEmojiRuntime, new AtomicReference<RuntimeException>())
        .stream(List.of(Msg.builder().textContent(completeEmojiPrefix).build()), List.of(), null)
        .blockLast();

    var completeRow = fullEmojiStore.attribution("attempt-complete", "node-b").orElseThrow();
    assertEquals(fullEmojiCallId.toString(), completeRow.modelCallId());
    assertEquals("INJECTED_COMPACTED", completeRow.status(), "完整原始 emoji 应按 UTF-16 正常计入");
    assertEquals(25, completeRow.injectedChars(), "23 个 ASCII 字符 + 完整 emoji(2 UTF-16 码元) = 25");
  }
}
