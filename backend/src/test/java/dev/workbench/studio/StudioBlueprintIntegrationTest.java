package dev.workbench.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.workbench.app.WorkbenchApplication;
import dev.workbench.studio.BlueprintModels.Budget;
import dev.workbench.studio.BlueprintModels.Draft;
import dev.workbench.studio.BlueprintModels.Edge;
import dev.workbench.studio.BlueprintModels.HandoffContract;
import dev.workbench.studio.BlueprintModels.Node;
import dev.workbench.studio.BlueprintModels.PublishRequest;
import dev.workbench.studio.BlueprintModels.UpdateRequest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.server.ResponseStatusException;

/**
 * 蓝图草稿、条件更新、发布与归档的真实数据库闭环。
 *
 * <p>刻意不使用 mock：{@code SELECT ... FOR UPDATE}、复合外键与「0 行即 409」都只有打到真实 schema 才能证明。
 */
@SpringBootTest(
    classes = WorkbenchApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:studio_blueprint_flow;DB_CLOSE_DELAY=-1",
      "workbench.workspace-root=${java.io.tmpdir}/agent-workbench-studio-blueprint"
    })
class StudioBlueprintIntegrationTest {
  @Autowired private BlueprintService blueprints;
  @Autowired private StudioStore store;

  private static Node node(String key, String role, String kind, List<String> reads) {
    return new Node(
        key,
        "节点 " + key,
        role,
        kind,
        "builtin-" + kind,
        null,
        reads,
        List.of(),
        List.of("out-" + key + ".md"),
        new Budget(4, 2),
        null,
        false,
        0,
        0);
  }

  private static Draft draft(String name) {
    return new Draft(
        name,
        "集成测试蓝图",
        "TEXT_ONLY",
        2,
        List.of(node("analyze", "WORKER", "analyst", List.of()), node("review", "REVIEWER", "reviewer", List.of())),
        List.of(new Edge("analyze", "review", new HandoffContract(List.of("out-analyze.md"), "复核"), false)),
        List.of());
  }

  @Test
  void createUpdatePublishAndArchiveFollowDigestGuards() {
    var created = blueprints.create(draft("工作室闭环"));
    assertEquals("DRAFT", created.status());
    assertEquals(0, created.currentVersion());
    assertNotNull(created.draftSha256());
    assertEquals(created.draftSha256(), blueprints.get(created.id()).draftSha256());

    // 条件更新：摘要不匹配必须 409，且不落库。
    var conflict =
        assertThrows(
            ResponseStatusException.class,
            () ->
                blueprints.update(
                    created.id(), new UpdateRequest("0".repeat(64), draft("工作室闭环 v2"))));
    assertEquals(409, conflict.getStatusCode().value());
    assertEquals("工作室闭环", blueprints.get(created.id()).name());

    var updated =
        blueprints.update(created.id(), new UpdateRequest(created.draftSha256(), draft("工作室闭环 v2")));
    assertEquals("工作室闭环 v2", updated.name());
    assertFalse(updated.draftSha256().equals(created.draftSha256()));

    // 只读校验与发布都必须认可同一份草稿摘要。
    var validation = blueprints.validate(updated.draft());
    assertTrue(validation.valid(), validation.errors().toString());
    assertEquals(updated.draftSha256(), validation.draftSha256());

    var published = blueprints.publish(created.id(), new PublishRequest(updated.draftSha256()));
    assertEquals(1, published.version());
    assertEquals("TEXT_ONLY", published.requiredScope());
    assertEquals(2, published.maxAttempts());
    assertEquals(64, published.graphSha256().length());
    var counts = store.counts(created.id(), 1);
    assertEquals(2, counts.get("nodes"));
    assertEquals(1, counts.get("edges"));
    assertEquals(0, counts.get("revisionEdges"));
    assertEquals(1, blueprints.versions(created.id()).size());

    // 再次用旧摘要发布会 409（当前草稿摘要已随发布推进）。
    var stalePublish =
        assertThrows(
            ResponseStatusException.class,
            () -> blueprints.publish(created.id(), new PublishRequest("0".repeat(64))));
    assertEquals(409, stalePublish.getStatusCode().value());

    var archived = blueprints.archive(created.id());
    assertEquals("ARCHIVED", archived.status());
    var archivedPublish =
        assertThrows(
            ResponseStatusException.class,
            () -> blueprints.publish(created.id(), new PublishRequest(updated.draftSha256())));
    assertEquals(409, archivedPublish.getStatusCode().value());
    assertEquals(1, blueprints.versions(created.id()).size(), "归档不得删除历史版本");
  }

  @Test
  void validationRejectsWriteNodeWithoutIndependentReviewer() {
    var writeNode =
        new Node(
            "code",
            "写入节点",
            "WORKER",
            "coder",
            "builtin-coder",
            null,
            List.of("src/a.ts"),
            List.of("src/a.ts"),
            List.of(),
            null,
            null,
            false,
            0,
            0);
    var reviewWithReads =
        new Node(
            "review",
            "审查节点",
            "REVIEWER",
            "reviewer",
            "builtin-reviewer",
            null,
            List.of("src/a.ts"),
            List.of(),
            List.of(),
            null,
            null,
            false,
            0,
            0);
    var invalid =
        new Draft(
            "写蓝图",
            null,
            "WORKSPACE_WRITE_AUTHORIZED",
            2,
            List.of(writeNode, reviewWithReads),
            List.of(new Edge("code", "review", null, false)),
            List.of());
    assertThrows(ResponseStatusException.class, () -> blueprints.create(invalid));
    var validation = blueprints.validate(invalid);
    assertFalse(validation.valid());
    assertTrue(
        validation.errors().contains("NODE_WRITE_REQUIRES_INDEPENDENT_REVIEW:code"),
        validation.errors().toString());
  }
}
