package dev.workbench.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.domain.ExecutionScope;
import dev.workbench.domain.ExecutionScopeResolver;
import dev.workbench.framework.agent.definition.AgentDefinitionCatalog;
import dev.workbench.planning.BlueprintRunLauncher;
import dev.workbench.studio.BlueprintModels.Draft;
import dev.workbench.studio.BlueprintModels.LaunchRequest;
import dev.workbench.studio.BlueprintModels.Node;
import dev.workbench.workspace.WorkspaceAuthorizationService;
import dev.workbench.workspace.WorkspaceService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

/**
 * 启动幂等与「同键异参」冲突。
 *
 * <p>只验证编排契约本身：同键同参返回原运行、同键异参 409、首次启动恰好调用一次公共启动端口并写入一条幂等记录。
 */
class BlueprintLaunchServiceTest {
  private final ObjectMapper json = new ObjectMapper();
  private BlueprintService blueprints;
  private StudioStore store;
  private WorkspaceService workspaces;
  private WorkspaceAuthorizationService authorizations;
  private AgentDefinitionCatalog definitions;
  private BlueprintRunLauncher launcher;
  private dev.workbench.modelconnection.ModelConnectionService connections;
  private BlueprintLaunchService service;
  private StudioStore.LaunchRow captured;

  @BeforeEach
  void setUp() {
    blueprints = mock(BlueprintService.class);
    store = mock(StudioStore.class);
    workspaces = mock(WorkspaceService.class);
    authorizations = mock(WorkspaceAuthorizationService.class);
    definitions = mock(AgentDefinitionCatalog.class);
    launcher = mock(BlueprintRunLauncher.class);
    connections = mock(dev.workbench.modelconnection.ModelConnectionService.class);
    var scopes = mock(ExecutionScopeResolver.class);
    when(scopes.current()).thenReturn(ExecutionScope.LOCAL);
    when(workspaces.listOwned()).thenReturn(List.of());
    when(authorizations.prepare(any(), any(), any(), any()))
        .thenReturn(new WorkspaceAuthorizationService.Prepared(List.of(), List.of(), List.of(), List.of()));
    when(definitions.forLegacyRole(any()))
        .thenReturn(new dev.workbench.framework.agent.definition.AgentDefinitionRef("analyst", 1));
    when(store.findLaunch(anyString(), anyString()))
        .thenAnswer(invocation -> Optional.ofNullable(captured));
    Mockito.doAnswer(
            invocation -> {
              captured =
                  new StudioStore.LaunchRow(
                      "launch-1",
                      invocation.getArgument(0),
                      invocation.getArgument(1),
                      invocation.getArgument(2),
                      invocation.getArgument(3),
                      invocation.getArgument(4),
                      invocation.getArgument(5),
                      "2026-11-29T00:00:00Z");
              return null;
            })
        .when(store)
        .insertLaunch(any(), any(), any(), any(), anyInt(), any());
    service =
        new BlueprintLaunchService(
            blueprints,
            store,
            scopes,
            workspaces,
            authorizations,
            definitions,
            launcher,
            mock(
                dev.workbench.store.RunRecordReadPort.class,
                org.mockito.Mockito.RETURNS_DEEP_STUBS),
            connections,
            new org.springframework.transaction.support.TransactionTemplate(
                mock(org.springframework.transaction.PlatformTransactionManager.class)),
            json);
  }

  private void version(Draft snapshot) {
    when(blueprints.requireVersion("bp-1", 1))
        .thenReturn(
            new StudioStore.VersionRow(
                "bp-1",
                1,
                "TEXT_ONLY",
                1,
                BlueprintGraph.digest(json, snapshot),
                BlueprintGraph.write(json, snapshot),
                "2026-11-29T00:00:00Z"));
  }

  private static Draft textOnlySnapshot() {
    return new Draft(
        "纯文本蓝图",
        "测试",
        "TEXT_ONLY",
        1,
        List.of(
            new Node(
                "analyze",
                "分析",
                "WORKER",
                "analyst",
                "builtin-analyst",
                null,
                List.of(),
                List.of(),
                List.of(),
                null,
                null,
                false,
                0,
                0)),
        List.of(),
        List.of());
  }

  private static LaunchRequest request(String clientRequestId, String goal) {
    return new LaunchRequest(null, goal, "mock", null, clientRequestId, List.of(), List.of());
  }

  @Test
  void globExpandsOnlyWithinAuthorizedFiles() {
    var workspace = mock(WorkspaceService.Workspace.class);
    when(workspace.id()).thenReturn("ws-1");
    when(workspaces.listOwned()).thenReturn(List.of(workspace));
    when(workspaces.authorizedFiles(eq("ws-1"), any(), any()))
        .thenReturn(List.of("src/a.java", "src/b.java", "notes.md"));
    var node =
        new Node(
            "code",
            "实现",
            "WORKER",
            "coder",
            "builtin-coder",
            null,
            List.of("src/*.java"),
            List.of("src/*.java"),
            List.of(),
            null,
            null,
            true,
            0,
            0);
    version(workspaceSnapshot(node));
    var captured = org.mockito.ArgumentCaptor.forClass(BlueprintRunLauncher.Launch.class);
    service.launch("bp-1", 1, new LaunchRequest("ws-1", "目标", "mock", null, "req-glob", List.of(), List.of()));
    verify(launcher).launch(captured.capture());
    assertEquals(
        List.of("src/a.java", "src/b.java"),
        captured.getValue().plan().nodes().getFirst().writeFiles(),
        "glob 必须在授权文件集内展开");
  }

  @Test
  void overlappingGlobsResolvingToSameFileAreRejected() {
    var workspace = mock(WorkspaceService.Workspace.class);
    when(workspace.id()).thenReturn("ws-1");
    when(workspaces.listOwned()).thenReturn(List.of(workspace));
    when(workspaces.authorizedFiles(eq("ws-1"), any(), any()))
        .thenReturn(List.of("src/a.java", "other/a.java"));
    var first =
        new Node(
            "code", "实现甲", "WORKER", "coder", "builtin-coder", null,
            List.of("src/*.java"), List.of("src/*.java"), List.of(), null, null, true, 0, 0);
    var second =
        new Node(
            "code2", "实现乙", "WORKER", "coder", "builtin-coder", null,
            List.of("**/a.java"), List.of("**/a.java"), List.of(), null, null, false, 0, 0);
    version(workspaceSnapshot(first, second));
    when(workspaces.authorizedFiles(eq("ws-1"), any(), any()))
        .thenReturn(List.of("src/a.java", "other/a.java"));
    var error =
        assertThrows(
            ResponseStatusException.class,
            () -> service.launch("bp-1", 1, new LaunchRequest("ws-1", "目标", "mock", null, "req-g2", List.of(), List.of())));
    assertEquals(422, error.getStatusCode().value(), "两个 glob 展开到同一文件必须拦截");
  }

  @Test
  void writeGlobMatchingNothingIsRejected() {
    var workspace = mock(WorkspaceService.Workspace.class);
    when(workspace.id()).thenReturn("ws-1");
    when(workspaces.listOwned()).thenReturn(List.of(workspace));
    when(workspaces.authorizedFiles(eq("ws-1"), any(), any()))
        .thenReturn(List.of("src/a.java"));
    var node =
        new Node(
            "code", "实现", "WORKER", "coder", "builtin-coder", null,
            List.of("src/*.java"), List.of("src/*.kt"), List.of(), null, null, true, 0, 0);
    version(workspaceSnapshot(node));
    var error =
        assertThrows(
            ResponseStatusException.class,
            () -> service.launch("bp-1", 1, new LaunchRequest("ws-1", "目标", "mock", null, "req-g3", List.of(), List.of())));
    assertEquals(422, error.getStatusCode().value(), "写模式匹配为空必须阻断");
  }

  private static Draft workspaceSnapshot(Node... nodes) {
    return new Draft(
        "工作区蓝图",
        "测试",
        "WORKSPACE_WRITE_AUTHORIZED",
        1,
        List.of(nodes),
        List.of(),
        List.of());
  }

  @Test
  void userModelOverrideMustReferenceAnOwnedConnection() {
    var snapshot = textOnlySnapshot();
    var reviewer =
        new Node(
            "review",
            "审查",
            "REVIEWER",
            "reviewer",
            "builtin-reviewer",
            null,
            List.of(),
            List.of(),
            List.of(),
            null,
            new BlueprintModels.ModelOverride("user", "conn-other-user"),
            false,
            0,
            0);
    var nodes = new java.util.ArrayList<>(snapshot.nodes());
    nodes.add(reviewer);
    snapshot =
        new Draft(
            snapshot.name(),
            snapshot.description(),
            snapshot.requiredScope(),
            snapshot.maxAttempts(),
            List.copyOf(nodes),
            snapshot.edges(),
            snapshot.revisionEdges());
    version(snapshot);
    Mockito.when(connections.requireEnabledOwned("conn-other-user"))
        .thenThrow(new IllegalArgumentException("连接不属于当前用户"));
    var error =
        assertThrows(
            ResponseStatusException.class,
            () -> service.launch("bp-1", 1, request("req-user", "目标")));
    assertEquals(404, error.getStatusCode().value(), "外属 BYOK 连接按跨用户资源隔离统一 404");
    verify(launcher, never()).launch(any());
  }

  @Test
  void firstLaunchThenReplayWithSameKeyReturnsOriginalRun() {
    version(textOnlySnapshot());
    var first = service.launch("bp-1", 1, request("req-1", "目标 A"));
    assertFalse(first.replayed());
    verify(launcher, times(1)).launch(any());
    verify(store, times(1)).insertLaunch(any(), any(), any(), any(), anyInt(), any());

    var replay = service.launch("bp-1", 1, request("req-1", "目标 A"));
    assertTrue(replay.replayed(), "同键同参必须返回原运行");
    assertEquals(first.runId(), replay.runId());
    verify(launcher, times(1)).launch(any());
  }

  @Test
  void sameKeyWithDifferentArgsIsConflict() {
    version(textOnlySnapshot());
    service.launch("bp-1", 1, request("req-1", "目标 A"));
    var conflict =
        assertThrows(
            ResponseStatusException.class,
            () -> service.launch("bp-1", 1, request("req-1", "目标 B")));
    assertEquals(409, conflict.getStatusCode().value());
    verify(launcher, times(1)).launch(any());
  }

  @Test
  void launchWithoutIdempotencyKeyAlwaysCreatesNewRun() {
    version(textOnlySnapshot());
    service.launch("bp-1", 1, request(null, "目标 A"));
    service.launch("bp-1", 1, request(null, "目标 A"));
    verify(launcher, times(2)).launch(any());
    verify(store, never()).insertLaunch(any(), any(), any(), any(), anyInt(), any());
  }
}
