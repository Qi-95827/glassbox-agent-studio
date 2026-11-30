package dev.workbench.planning;

import dev.workbench.domain.RunLimits;
import dev.workbench.domain.TaskDefinition;
import dev.workbench.framework.workflow.plan.CandidateRunPlan;
import dev.workbench.workspace.WorkspaceAuthorizationService;
import java.util.UUID;

/**
 * 蓝图启动的唯一公共端口。
 *
 * <p>由 {@code dev.workbench.orchestration.RunService} 实现：在单事务内完成计划物化，事务提交后<b>只</b>派发一次；
 * 物化失败直接回滚且 0 派发。任何平行执行器或重复物化都必须被这条契约排除。
 */
public interface BlueprintRunLauncher {
  /**
   * 启动一次运行。
   *
   * @param launch 已通过工作区展开与写集互斥校验的物化输入
   */
  void launch(Launch launch);

  record Launch(
      TaskDefinition task,
      UUID runId,
      RunLimits limits,
      CandidateRunPlan plan,
      WorkspaceAuthorizationService.Prepared workspaceScope,
      BudgetPricing pricing,
      String message) {}
}
