package dev.workbench.studio;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.app.WorkbenchApplication;
import dev.workbench.domain.ModelMode;
import dev.workbench.framework.agent.execution.AgentExecutionRequest;
import dev.workbench.framework.model.AgentModelProvider;
import dev.workbench.framework.model.AgentModelRegistry;
import dev.workbench.framework.model.ModelClient;
import dev.workbench.infrastructure.agentscope.AgentScopeModelClient;
import dev.workbench.studio.BlueprintModels.Budget;
import dev.workbench.studio.BlueprintModels.Draft;
import dev.workbench.studio.BlueprintModels.Edge;
import dev.workbench.studio.BlueprintModels.HandoffContract;
import dev.workbench.studio.BlueprintModels.LaunchRequest;
import dev.workbench.studio.BlueprintModels.Node;
import dev.workbench.studio.BlueprintModels.PublishRequest;
import dev.workbench.store.RunRecordService;
import dev.workbench.workspace.WorkspaceService;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/**
 * 高危私有 HTTP 工具在审批暂停期间轮换凭据：恢复后适配器必须在发送前拒绝，受控客户端 0 调用。
 *
 * <p>模型夹具只调用装配清单里真实存在的 {@code http_private_*}；工具调用正文与 input 使用同一 JSON。
 */
@SpringBootTest(
    classes = WorkbenchApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:private_http_rotate_approval2;DB_CLOSE_DELAY=-1",
      "workbench.workspace-root=${java.io.tmpdir}/agent-workbench-http-rotate2"
    })
@Import(PrivateHttpRotateDuringApprovalIntegrationTest.StubModel.class)
class PrivateHttpRotateDuringApprovalIntegrationTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String CONFIG =
      "{\"origin\":\"https://api.example.com\",\"method\":\"POST\",\"pathTemplate\":\"/v1/x\","
          + "\"allowedQueryKeys\":[],\"allowedPathPatterns\":[],\"maxBytes\":1024,"
          + "\"timeoutMs\":5000,\"maxResponseBytes\":4096}";

  @TestConfiguration
  static class StubModel {
    @Bean
    @Primary
    AgentModelRegistry httpToolRegistry() {
      return new AgentModelRegistry(
          List.of(
              new AgentModelProvider() {
                @Override
                public ModelMode mode() {
                  return ModelMode.MOCK;
                }

                @Override
                public ModelClient create(AgentExecutionRequest request) {
                  return new AgentScopeModelClient(new HttpToolCallModel());
                }
              }));
    }
  }

  private static final class HttpToolCallModel implements Model {
    private final AtomicBoolean called = new AtomicBoolean();

    @Override
    public String getModelName() {
      return "http-tool-call-stub";
    }

    @Override
    public int getContextWindowSize() {
      return 0;
    }

    @Override
    public reactor.core.publisher.Flux<ChatResponse> stream(
        List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
      boolean toolResultSeen =
          messages.stream()
              .flatMap(message -> message.getContent().stream())
              .anyMatch(block -> block instanceof ToolResultBlock);
      if (toolResultSeen || called.getAndSet(true)) {
        return reactor.core.publisher.Flux.just(
            ChatResponse.builder()
                .content(List.of(TextBlock.builder().text("HTTP 调用结束").build()))
                .build());
      }
      var tool =
          tools.stream()
              .filter(schema -> schema.getName().startsWith("http_private_"))
              .findFirst()
              .orElse(null);
      if (tool == null) {
        return reactor.core.publisher.Flux.just(
            ChatResponse.builder()
                .content(List.of(TextBlock.builder().text("无 HTTP 工具").build()))
                .build());
      }
      Map<String, Object> input =
          Map.of("pathParams", "{}", "query", "{}", "body", "{\"probe\":1}");
      try {
        return reactor.core.publisher.Flux.just(
            ChatResponse.builder()
                .content(
                    List.of(
                        ToolUseBlock.builder()
                            .id("http-call-" + java.util.UUID.randomUUID())
                            .name(tool.getName())
                            .input(input)
                            .content(JSON.writeValueAsString(input))
                            .build()))
                .build());
      } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
        return reactor.core.publisher.Flux.just(
            ChatResponse.builder()
                .content(List.of(TextBlock.builder().text("参数序列化失败").build()))
                .build());
      }
    }
  }

  @Autowired private BlueprintService blueprints;
  @Autowired private BlueprintLaunchService launches;
  @Autowired private WorkspaceService workspaces;
  @Autowired private RunRecordService runs;
  @Autowired private dev.workbench.privateagent.PrivateComponentService components;
  @Autowired private dev.workbench.privateagent.PrivateToolConfigService tools;
  @Autowired private dev.workbench.tool.ToolApprovalService approvals;
  @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
  @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
  private dev.workbench.framework.outbound.PinnedOutboundHttpClient outbound;

  private static String secret(String token) {
    return "{\"headers\":{\"Authorization\":\"Bearer " + token + "\"}}";
  }

  @Test
  void revokedCredentialAfterApprovalPauseBlocksDelivery() throws Exception {
    String ws =
        workspaces.createIdeaWorkspace(List.of("index.html", "app.js", "a.txt")).id();
    var tool =
        components.publishTool(
            components
                .createTool(
                    new dev.workbench.privateagent.PrivateComponentModels.ToolRequest(
                        "轮换 HTTP", "受控 HTTP", "HTTP", List.of(), "v2", "HIGH", CONFIG,
                        secret("sk-rotation-one"), null))
                .id());
    int toolVersion = tools.toolVersions(tool.id()).getFirst().currentVersion();
    var agent =
        components.publishAgent(
            components
                .createAgent(
                    new dev.workbench.privateagent.PrivateComponentModels.AgentRequest(
                        "HTTP Coder", "调用受控 HTTP", "按目标调用", "返回调用结果", "CODER", true,
                        "mock", List.of(),
                        List.of(
                            new dev.workbench.privateagent.PrivateComponentModels.ComponentRef(
                                tool.id(), toolVersion)),
                        "FIXED", "private-agent-v2",
                        List.of("WORKSPACE_READ", "WORKSPACE_WRITE"), List.of(),
                        new dev.workbench.privateagent.PrivateComponentModels.BudgetSpec(2, 2),
                        java.util.Map.of()))
                .id());
    var call =
        new Node(
            "call-http", "调用 HTTP", "WORKER", "private", "pa-" + agent.id(), 1,
            List.of("a.txt"), List.of("a.txt"), List.of(), new Budget(2, 2), null, false, 0, 0);
    var review =
        new Node(
            "review", "审查", "REVIEWER", "reviewer", "builtin-reviewer", null,
            List.of(), List.of(), List.of(), new Budget(2, 2), null, false, 0, 0);
    var created =
        blueprints.create(
            new Draft(
                "轮换 HTTP 蓝图", "集成测试", "WORKSPACE_WRITE_AUTHORIZED", 1,
                List.of(call, review),
                List.of(
                    new Edge("call-http", "review", new HandoffContract(List.of(), "复核"), false)),
                List.of()));
    String blueprintId =
        blueprints.publish(created.id(), new PublishRequest(created.draftSha256())).blueprintId();
    var launched =
        launches.launch(
            blueprintId,
            1,
            new LaunchRequest(ws, "目标", "mock", null, "rotate-approval-2", List.of(), List.of()));
    assertNotNull(launched.runId());

    var pending = java.util.Optional.<dev.workbench.tool.ToolApprovalService.ApprovalView>empty();
    for (int attempt = 0; attempt < 200 && pending.isEmpty(); attempt++) {
      pending =
          approvals.list(launched.runId()).stream()
              .filter(view -> "PENDING".equals(view.status()))
              .findFirst();
      if (pending.isEmpty()) Thread.sleep(100);
    }
    assertTrue(pending.isPresent(), "高危私有 HTTP 工具必须进入审批暂停");
    tools.rotateSecret(tool.id(), secret("sk-rotation-two"), null);
    approvals.decide(
        launched.runId(),
        pending.get().id(),
        dev.workbench.framework.tool.ToolApprovalAction.APPROVE,
        null,
        null);
    String status = "";
    for (int attempt = 0; attempt < 200; attempt++) {
      status = String.valueOf(runs.run(launched.runId()).get("STATUS"));
      if (java.util.Set.of("FAILED", "LIMITED", "COMPLETED", "CANCELLED").contains(status)) break;
      Thread.sleep(100);
    }
    assertFalse("COMPLETED".equals(status), "轮换后恢复不得成功执行旧凭据工具");
    verify(outbound, never()).send(any(), any(), any(), any(), any(), any());
  }
}
