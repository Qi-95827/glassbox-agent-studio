package dev.workbench.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.workbench.app.WorkbenchApplication;
import dev.workbench.studio.BlueprintModels.Budget;
import dev.workbench.studio.BlueprintModels.Draft;
import dev.workbench.studio.BlueprintModels.LaunchRequest;
import dev.workbench.studio.BlueprintModels.Node;
import dev.workbench.studio.BlueprintModels.PublishRequest;
import dev.workbench.store.RunRecordService;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * 启动事务与幂等竞态（评审失败探针 ①）。
 *
 * <p>外层事务回滚后必须 0 派发、0 运行、0 幂等记录；并发同键同参只允许 1 运行 / 1 派发，
 * 同键异参必须 409。
 */
@SpringBootTest(
    classes = WorkbenchApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:blueprint_launch_tx;DB_CLOSE_DELAY=-1",
      "workbench.workspace-root=${java.io.tmpdir}/agent-workbench-launch-tx"
    })
class BlueprintLaunchTransactionIntegrationTest {
  @Autowired private dev.workbench.studio.BlueprintService blueprints;
  @Autowired private dev.workbench.studio.BlueprintLaunchService launches;
  @Autowired private RunRecordService records;
  @Autowired private RunService runs;
  @Autowired private TransactionTemplate transactions;
  @Autowired private JdbcTemplate jdbc;

  private static Node node(String key) {
    return new Node(
        key,
        "节点 " + key,
        "WORKER",
        "analyst",
        "builtin-analyst",
        null,
        List.of(),
        List.of(),
        List.of(),
        new Budget(2, 2),
        null,
        false,
        0,
        0);
  }

  private String publishedBlueprint() {
    var created =
        blueprints.create(
            new Draft(
                "事务与幂等",
                "集成测试",
                "TEXT_ONLY",
                2,
                List.of(node("analyze")),
                List.of(),
                List.of()));
    return blueprints.publish(created.id(), new PublishRequest(created.draftSha256())).blueprintId();
  }

  private static LaunchRequest request(String key, String goal) {
    return new LaunchRequest(null, goal, "mock", null, key, List.of(), List.of());
  }

  @Test
  void rollbackLeavesNoRunNoDispatchAndNoIdempotencyRow() {
    String blueprintId = publishedBlueprint();
    int tasksBefore = records.tasks().size();
    int dispatchBefore = runs.dispatchInvocationCount;
    String key = "tx-rollback-1";

    transactions.executeWithoutResult(
        status -> {
          launches.launch(blueprintId, 1, request(key, "回滚探针"));
          status.setRollbackOnly();
        });

    assertEquals(dispatchBefore, runs.dispatchInvocationCount, "回滚后不得派发");
    assertEquals(tasksBefore, records.tasks().size(), "回滚后不得留下任务/运行");
    assertEquals(
        0,
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM workflow_blueprint_launches WHERE client_request_id = ?",
            Integer.class,
            key),
        "回滚后不得留下幂等记录");
  }

  @Test
  void concurrentSameKeySameArgsProducesOneRunAndOneDispatch() throws Exception {
    String blueprintId = publishedBlueprint();
    String key = "tx-concurrent-same";
    int tasksBefore = records.tasks().size();
    int dispatchBefore = runs.dispatchInvocationCount;
    var ready = new CountDownLatch(2);
    var start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    AtomicInteger replays = new AtomicInteger();
    try {
      Future<?> first =
          pool.submit(
              () -> {
                ready.countDown();
                await(start);
                if (launches.launch(blueprintId, 1, request(key, "并发同参")).replayed())
                  replays.incrementAndGet();
              });
      Future<?> second =
          pool.submit(
              () -> {
                ready.countDown();
                await(start);
                if (launches.launch(blueprintId, 1, request(key, "并发同参")).replayed())
                  replays.incrementAndGet();
              });
      ready.await(5, TimeUnit.SECONDS);
      start.countDown();
      first.get(30, TimeUnit.SECONDS);
      second.get(30, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }
    assertEquals(1, replays.get(), "同键同参只允许一个真实启动，另一个必须标记 replayed");
    assertEquals(tasksBefore + 1, records.tasks().size(), "并发同键只能产生一个任务");
    assertEquals(dispatchBefore + 1, runs.dispatchInvocationCount, "并发同键只能派发一次");
  }

  @Test
  void concurrentSameKeyDifferentArgsConflicts() throws Exception {
    String blueprintId = publishedBlueprint();
    String key = "tx-concurrent-diff";
    var ready = new CountDownLatch(2);
    var start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    AtomicInteger conflicts = new AtomicInteger();
    try {
      Future<?> first =
          pool.submit(
              () -> {
                ready.countDown();
                await(start);
                try {
                  launches.launch(blueprintId, 1, request(key, "参数甲"));
                } catch (ResponseStatusException conflict) {
                  if (conflict.getStatusCode().value() == 409) conflicts.incrementAndGet();
                }
              });
      Future<?> second =
          pool.submit(
              () -> {
                ready.countDown();
                await(start);
                try {
                  launches.launch(blueprintId, 1, request(key, "参数乙"));
                } catch (ResponseStatusException conflict) {
                  if (conflict.getStatusCode().value() == 409) conflicts.incrementAndGet();
                }
              });
      ready.await(5, TimeUnit.SECONDS);
      start.countDown();
      first.get(30, TimeUnit.SECONDS);
      second.get(30, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }
    assertEquals(1, conflicts.get(), "同键异参必须有且仅有一方 409");
    assertTrue(
        jdbc.queryForObject(
                "SELECT COUNT(*) FROM workflow_blueprint_launches WHERE client_request_id = ?",
                Integer.class,
                key)
            <= 1);
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(5, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }
}
