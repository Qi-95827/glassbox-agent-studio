# V7 可视化拖拽 Agent 工坊与工作流工作室 · 概要设计（v2.0 评审修订版）

> **文档类型**：正式概要设计（已按独立架构评审报告完成 v2.0 全量修订，供复审签收与立项实施）  
> **适用项目**：Glass-Box Agent Studio（单机开源玻璃盒多 Agent 可视化与调试工作台）  
> **代码基线**：`master @ d619bd3`（核心生产代码与 `433d458` / `144edfd` 一致，另含 Ubuntu Linux CI 适配）  
> **修订时间**：2026-11-28  
> **前置演进备忘**：[V7_可视化拖拽Agent工坊与工作流工作室_演进方向.md](./V7_可视化拖拽Agent工坊与工作流工作室_演进方向.md)

---

## 一、定位红线与核心设计原则

V7 将平台从 **「透明看多 Agent 怎么跑」** 升级为 **「可视化亲手搭多 Agent 怎么跑」**，必须严守 **5 条不可妥协红线**：

1. **单机透明学习与调试工作台定位不变**：不做多租户 SaaS、企业 IAM/OIDC 或微服务拆分；保持单体 Spring Boot 3.5 + Java 21 + React 19/TypeScript + H2/PG 双库轻量运行形态。
2. **声明 ≠ 授权，且执行期与预览共用同一份能力契约**：用户自定义 Agent、工具与蓝图**只能收窄、绝不能扩大**权限；预览页、工具注册、`ToolGateway` 与 Gate 5.5 审批全部消费同一份服务端 `EffectiveToolGrant` 契约，杜绝「预览比实际窄」或「页面承诺审批而运行未挂起」。
3. **唯一主力执行引擎与单一启动事务**：蓝图启动必须经由唯一公共启动入口在单事务内完成物化与一次提交后派发，100% 交由 `WorkflowScheduler` 执行，严禁平行执行器与重复物化。
4. **零 RCE、受控出站与凭据边界严格隔离**：严禁宿主机 `eval`/任意 shell；L2 受控 HTTP 工具经 `framework.outbound` 专用守卫校验、按字节流硬限流（≤256 KB）、禁用重定向，**解密凭据严禁进入审批单、模型参数、异常或轨迹**。
5. **工程与迁移纪律**：H2 `V1~V18` 与 PG `V1~V8` 永久冻结；主代码零 `@Lob`、零旧时间 API；前端零 `dangerouslySetInnerHTML`、中英 i18n 1:1；ArchUnit 从 7 条扩展至 **9 条**（显式强制 `studio` 入度为 0 且纯层隔离）。

---

## 二、当前现状与差距分析（对照真实源码核实）

### 2.1 现有可复用底座（事实精确核对）

| 能力域 | 现有真实类、表与接口 | 已具备的真实能力与精确边界 |
|---|---|---|
| **私有组件管理** | `dev.workbench.privateagent.*`（`PrivateComponentController` `/api/my/skills`、`/api/my/tools`、`PUT /api/my/tools/{id}`、`/api/my/agents`、`POST /api/my/agents/draft`）；表 `private_skills` / `private_skill_versions`、`private_tools` / `private_tool_versions`、`private_agents`（存 `skill_refs_json`/`tool_refs_json`）/ `private_agent_versions`（存不可变 `components_json` + `spec_sha256`） | 支持草稿 → 发布不可变版本 → 归档；通过 `AgentDefinitionRef("pa-" + id, version)` 接入 `AgentDefinitionCatalog`；`privateagent` 实际依赖 `{domain, framework, infrastructure, modelconnection, persistence}`（含 `PrivateAgentDraftService:39` 对 `modelconnection` 的依赖） |
| **MCP 与风险审批** | `UserMcpServerEntity` / `UserMcpToolEntity`（`V10`）、`McpToolProvider`、`McpToolAdmission`、`ConservativeToolRiskPolicy`、`ToolApprovalService` | `McpToolProvider.bindingsForRun()` 返回任务所有者启用的**全部** MCP 工具，仅按角色和风险过滤；`ConservativeToolRiskPolicy:33` 对常规授权写入评为 `MEDIUM`（仅敏感路径与 `mcp::` 写评 `HIGH`）；`ToolApprovalService:75,244` 会持久化并向前端返回 `originalArgsJson`/`editedArgsJson`，且审批复用未比较私有工具摘要 |
| **图校验、摘要与候选修订** | `PlanDraftValidationController`（`POST /api/plans/validate-draft`，**仅当请求带 `input != null` 时才运行完整 `PlanCandidateValidator` 业务规则**）、`PlanDraftConflictAnalyzer`（仅比较规范化具体路径）、`PlanGraphFingerprint`（已演进至 **v1–v8**：v6 规格、v7 绑定、v8 反思回边）、`PlanCandidateDialog`（已支持保存候选修订 `PlanCandidateRevisionService`）、`PlanCandidateConfirmationService`（行锁 + 模型组合/BYOK/宿主密钥/价格预算全校验 + `CandidateRunPersister`） | `CandidateRunPlan` 节点上限为 8（`CandidateRunPlan:21`），`Node` 尚无预算/模型覆盖/交接契约字段；`PlanInitializationWriter` 与 `RunDispatchService` 均为包私有；`plan_nodes` 双库已建有 `max_node_model_calls`（1..20）与 `max_node_tool_calls`（0..20）列及约束 |
| **运行调度与既有连线能力** | `WorkflowScheduler`（断点匹配节点 UUID，`WorkflowScheduler:480`）、`RunLockRegistry`（64 槽按 `runId` 分段）、`WorkflowNodeClaimer`（模型调用前即落 `workflow_handoffs` 与 `workflow_handoff_checks` 系统检查回执）、`StructuredHandoffExtractor`（派生四项校验）、`RunDetailPage` / `NodeInspector`（已支持点击画布边、区分反思边并按边过滤交接回执） | 现有漏斗投影（`ExecutionNodeDetailProjector:158`）默认取节点最近一次含装配快照的尝试；`ContextSegmentEstimator:83` 的 `HANDOFF` 是整次模型调用汇总估算，双上游汇聚时无法拆到单边 |
| **双库迁移与测试基线** | H2 `V1~V18`（由 `LegacySchemaUpgradeIntegrationTest` 验证 H2 升级），PG `V1~V8`（由 `PostgresPgVectorIntegrationTest` 在 `WORKBENCH_PG_TEST=true` 时验证）；本地鉴权过滤器 `AuthenticationFilter` 在 `!auth.initialized()` 时保留 `LOCAL` 模式 | V7 新增的所有迁移（H2 `V19/V20/V21`、PG `V9/V10/V11`）均为待实施设计，必须在各自真实库引擎下分别验证 |

### 2.2 V7 真正新增的价值与 6 大待补齐缺口

| 编号 | 精确缺口（对应源码位置） | V7 新增价值 |
|---|---|---|
| **GAP-1** | 私有 `CODER` 在 5 处受限：`PrivateAgentService:40`、`PrivateAgentDraftService:30`、`PlanCandidateValidator:507`、`AgentToolRegistry:72`（仅从 `authorizedPaths` 过滤读/搜）及 `PlanExecutionGuard:103`（独立审查要求直接下游 `REVIEWER` 且 **`workspaceRead == false`**） | 打通受控私有 `CODER` 全链路，同时保持写白名单、独立无读权审查与 Gate 5.5 硬约束 |
| **GAP-2** | 私有 Agent 无法在单一版本中显式声明「内置工具 + 私有工具 + MCP 子集 + 默认预算 + 结构化 Prompt」，且内置与私有工具目前是二选一装配（`AgentScopeExecutor:264`） | 建立 `private-agent-v2` 显式协议与统一混合装配契约（V2 显式空白名单授予 0 项），提供多轮 AI Prompt 工坊、版本 Diff 与无密钥配方文件视图 |
| **GAP-3** | `PrivateToolConfigService:29` 仅支持 `READ`/`SEARCH`；无受控 L1 `WRITE` 与 L2 `HTTP` 工具；`OutboundUrlGuard` 尚无带查询串的受控工具请求契约，现有 HTTP 读取用 `ofString()` 无流式字节限流 | 补齐 L1 受控单文件写与 L2 受控 HTTP 工具（`framework.outbound` 专用守卫 + 流式 256 KB 限流 + 审批边界外注密） |
| **GAP-4** | `PlanComposerCanvas` 仅附着单次候选弹窗，无跨任务可复用、可版本化的多 Agent 工作流蓝图与三栏拖拽工作室 | 新增 `dev.workbench.studio` 蓝图域与 `/studio` 三栏拖拽工作室，支持版本发布、复合外键约束与一键按工作区动态展开并启动 |
| **GAP-5** | `CandidateRunPlan` 缺少 `requiredScope`、`maxAttempts`、节点预算、节点模型覆盖、边交接契约与蓝图来源绑定 | 扩展 `CandidateRunPlan v2` 与 `PlanGraphFingerprint v9`，经单一公共启动入口落库并交由 `WorkflowScheduler` 执行 |
| **GAP-6** | 运行态点边仅能看下游节点过滤后的回执，无法按精确尝试对比上下游漏斗，也无法归因单条边在多上游/反思/复用/冷清理场景下是否真的进入某次模型调用 | 新增边级尝试枚举与按 `receiverAttemptId + dependencyNodeId` 精确归因的三列真相抽屉 + 显式五态降级语义 |

---

## 三、建设目标、范围边界与关键拍板

### 3.1 核心目标
1. **AI Prompt 工坊与统一能力装配（V7-1）**：多轮 AI 梳理结构化 Prompt → 审核发布 `private-agent-v2` → 一站式勾选 Skill / 内置工具 / L1 声明式工具（含受控 `WRITE`）/ L2 受控 `HTTP` 工具 / MCP 子集 + 默认预算 → 实时预览与运行期完全同源的「预期工具权限漏斗」。
2. **三栏拖拽工作室与可复用工作流蓝图（V7-2）**：左资产库拖拽 + 中 React Flow 画布（实线交接边 + 虚线反思回边 + 实时冲突标红）+ 右节点/连线双态检查器 → 行锁发布不可变蓝图版本 → 按目标工作区动态解析路径并二次验冲突 → 单事务物化启动 `WorkflowScheduler`。
3. **按尝试精确归因的交接三列透视（V7-3）**：运行态点击画布交接边，先选具体交接轮次（`receiverAttemptId`），同屏呈现「上游真实交付与写证据 | 平台校验、断点与同尝试上下游权限收窄 | 下游单边真实上下文注入状态与 Token 归因」。

### 3.2 非目标与 4 项明确拍板
- **非目标**：不做宿主机脚本 `eval`/任意 shell；不做 L3 Docker 脚本工具；不做嵌套子工作流；不建第二套执行引擎。
- **拍板 1（路径模式与写集复核）**：蓝图保存相对路径/Glob 模式；启动时按目标工作区授权文件展开为具体路径，展开后**必须再次运行 `PlanDraftConflictAnalyzer`** 验证真实写集互斥，越权或写模式匹配为空直接阻断。
- **拍板 2（`semantic_role` 与独立审查语义）**：蓝图节点 `semantic_role`（`COORDINATOR` / `WORKER` / `REVIEWER`）**仅用于画布视觉分组**；一切权限与独立审查判定严格以绑定 Agent 版本的真实 `AgentRole` 为准，且满足独立审查的 `REVIEWER` 必须同时满足 **`workspaceRead == false`**（与 `PlanExecutionGuard:103` 100% 一致）。
- **拍板 3（边断点首期语义）**：鉴于 `workflow_plan_controls` 与 `WorkflowScheduler:480` 按节点 UUID 触发断点，V7-2 将连线 `breakpoint_on_handoff` 显式归一为接收节点的 `breakpointBefore`（汇聚节点上语义为「全部直接上游完成、本节点启动前暂停」），前端检查器与验收用例如实说明该语义，不做隐式伪装。
- **拍板 4（本地身份模式继承）**：`/api/studio/**` 与新增 `/api/my/**` 端点严格继承现有 `AuthenticationFilter:54` 与 `SecurityConfiguration:107` 策略——未初始化单机模式归属 `LOCAL`（本地来源仍受 `LocalOriginFilter` 保护），初始化账号后强制登录态 + 写请求 CSRF + `owner_scope_key` 严格隔离。

---

## 四、总体架构与 ArchUnit 9 规边界设计

### 4.1 分层与包间端口架构

```mermaid
flowchart TB
    subgraph FE["前端 (React 19 + TypeScript 严格契约)"]
        AG["/agents 私有 Agent 工坊"]
        ST["/studio 三栏拖拽工作流工作室"]
        RD["/runs/:id 运行态画布 + 三列交接抽屉"]
    end

    subgraph CTRL["Controller 层 (零 JPA 依赖)"]
        PC["PrivateComponentController (/api/my/**)"]
        SC["WorkflowStudioController (/api/studio/**)"]
        DC["ExecutionViewController (扩展 handoff-edges)"]
    end

    subgraph APP["业务编排层 (严格 DAG，studio 入度=0)"]
        STU["dev.workbench.studio (新增顶层包)\nBlueprintService · BlueprintValidator · BlueprintLaunchService"]
        PA["dev.workbench.privateagent\nAgent/Skill/Tool v2 · Prompt工坊 · 漏斗预览"]
        PL["dev.workbench.planning\nBlueprintRunLauncher端口 · PlanService · PlanGraphFingerprint v9"]
        OR["dev.workbench.orchestration\nRunService(实现BlueprintRunLauncher) · WorkflowScheduler"]
        DL["dev.workbench.delivery\nHandoffEdgeProjector"]
    end

    subgraph CORE["受控内核与基础设施"]
        FW["dev.workbench.framework\nEffectiveToolGrant · ToolGateway · ToolHttpRequestGuard · BoundedHttpBodyReader · JsonLeafMasker"]
        INF["dev.workbench.infrastructure\nAgentScopeExecutor(混合装配) · AgentToolRegistry · HttpPrivateToolAdapter · McpToolProvider(按子集过滤)"]
        DB["dev.workbench.persistence\nH2 V19/V20/V21 · PG V9/V10/V11 · 零 @Lob"]
    end

    AG --> PC --> PA
    ST --> SC --> STU
    RD --> DC --> DL

    STU --> PA
    STU --> PL
    STU --> INF
    OR --> PL
    OR --> INF
    PA --> FW
    PA --> INF
    INF --> FW
    STU --> DB
    PA --> DB
    PL --> DB
    DL --> DB
```

### 4.2 ArchUnit 规则升级（7 条 → 9 条）与职责边界
- 保留全部既有 7 条规则，在 V7-2 同步新增 2 条**可失败架构测试**：
  - **规则 8（`noPackageMayDependOnStudio`）**：`dev.workbench.studio..` 之外的任何类禁止依赖 `dev.workbench.studio..`（用测试硬保证 `in-degree(studio) == 0`，而非口头推论）。
  - **规则 9（纯层扩展）**：将 `"dev.workbench.studio.."` 加入 `domainMustStayPure` 与 `frameworkMustNotDependOnBusinessOrPersistence` 禁止清单。
- 运行内核若需要读取边契约，只依赖 `dev.workbench.framework.workflow.plan` 的纯值对象（`PlanEdgeContract`），绝不反向 `import dev.workbench.studio`。
- 明确验收口径：ArchUnit 规则 7 只约束 JDK `HttpClient` 工厂调用点；L2 HTTP 的 URL 冻结、SSRF 拦截、禁重定向、256 KB 流式截断、总超时与凭据零泄露必须由专用行为测试 `HttpPrivateToolAdapterSecurityTest` 逐项验证。

---

## 五、核心签收映射表（三张端到端契约表）

### 表 1：工具声明 → 实际执行授权 → Gate 5.5 审批闭环映射表（关闭 P0-1 & P0-2）

所有预览、实际注册、`beforeTool` 与 Gate 5.5 审批**共用同一份服务端不可变值对象 `EffectiveToolGrant`**（位于 `dev.workbench.framework.tool`）：
`record EffectiveToolGrant(String exposedName, ToolKind kind, String sourceKind, String sourceId, int sourceVersion, String specSha256, ToolEffect effect, ToolRiskLevel minimumRiskLevel, List<String> allowedPaths, List<String> allowedExtensions)`。

| 工具来源 | 声明落点与协议判别 | 执行期实际注册与权限裁剪代码 | 风险与 Gate 5.5 审批绑定 | 必测失败用例 |
|---|---|---|---|---|
| **内置受控工具** (`WORKSPACE_READ`/`SEARCH`/`WRITE` 等) | `private_agent_versions.spec_protocol == 'private-agent-v2'` 时读取 `builtin_tools_json`（空 `[]` 授 0 项）；`v1` 保持旧推导 | `AgentScopeExecutor` 改为**统一混合装配**（内置 + 私有 + MCP 同存于同一 `Toolkit`，不再二选一）；`WORKSPACE_WRITE` 仅允许 `CODER` 且受 `context.writePaths()` 约束 | 经 `ToolRiskContext` 传入 `minimumRiskLevel`；最终风险 = `max(policyRisk, grant.minimumRiskLevel())` | V2 显式 `builtin_tools_json=[]` 时 `Toolkit` 注册 0 个内置工具；`ANALYST`/`REVIEWER` 声明 `WRITE` 在发布与装配双阶段被拒 |
| **L1 声明式私有工具** (`READ` / `SEARCH` / `WRITE`) | `private_tools` / `private_tool_versions`（`spec_protocol = 'private-tool-v2'`、`executor_kind`、`file_extensions_json`、`config_json.allowedPathPatterns`、`risk_level`） | `AgentToolRegistry.assemblePrivate()`：**`WRITE` 使用 `context.writePaths()`（绝不用 `authorizedPaths`）** 与任务授权、扩展名、`allowedPathPatterns` 求三重交集，保留 `expectedSha256` 乐观锁；`editedValidate` 对改参后路径重新跑完整三重交集 | `WRITE` 服务端强制 `minimumRiskLevel = HIGH`（忽略前端降级）；`ToolApprovalService` 审批键绑定 `(exposedName, sourceVersion, specSha256, targetPaths, finalArgsSha256)` | ① 私有 `CODER` 正常写入授权文件并触发审批单且仅写 1 次；② 仅在读集不在写集的文件拒绝写入；③ 人工改参越界被 `editedValidate` 拦截；④ 更新工具版本后旧审批单不复用 |
| **L2 受控 HTTP 工具** (`HTTP`: `GET`/`POST`/`PUT`) | `private_tool_versions.config_json` 冻结 `origin`（无 query/fragment/userinfo）、`method`、`pathTemplate`、`allowedQueryKeys`、`timeoutMs(≤30s)`、`maxResponseBytes(≤256KB)`；密文独立存于 `private_tool_secret_versions(tool_id, secret_version, encrypted_secret_json)` | `framework.outbound.ToolHttpRequestGuard`：按 URI 组件分别编码路径段与查询值，拼接在冻结 `origin` 下，执行期调用 `requireSafe(uri, allowLoopback=false)`（**L2 默认强制禁回环**，独立于本地模型 `allow-loopback` 开关）；`BoundedHttpBodyReader` 用 `BodyHandlers.ofInputStream()` 按实际读取字节硬限 256 KB 并立即取消超限流，总时限覆盖响应体读取 | `POST`/`PUT` 与任何含写语义操作强制 `minimumRiskLevel = HIGH`；**解密凭据仅在 Gate 5.5 审批放行且 `requireSafe` 通过后，于 `HttpPrivateToolAdapter.send()` 内直接注入 `HttpRequest.Builder`，绝不进入 `argsJson`、`editedArgsJson`、审批表、配方、异常或轨迹** | ① 含查询参数注入 `@`/`..`/`#` 或指向私网/回环均被拒；② 302 重定向至内网被 `Redirect.NEVER` 拦截；③ 返回 512 KB 响应在 256 KB 处中止；④ 审批表、`tool_call_traces`、异常堆栈与配方导出中解密 Header 出现次数为 0 |
| **外部 MCP 工具子集** (`mcp::<slug>::<name>`) | `private_agent_versions.mcp_tool_refs_json` 固定 `{serverId, serverSlug, toolName, pinnedSchemaSha256, pinnedRiskLevel}`；`v2` 显式 `[]` 授 0 项，`v1` 维持旧行为 | `McpToolProvider.bindingsForRun(runId, pinnedRefs)` 按白名单精确筛选，再过 `McpToolAdmission.decide(role, currentRisk)`；重探测漂移策略：工具禁用/删除 → 立即拒装（`MCP_TOOL_UNAVAILABLE`）；风险升为 `HIGH` → 立即强制 Gate 5.5 或对 `ANALYST` 剥离；`schemaSha256` 漂移 → 漏斗标 `SCHEMA_DRIFTED` 且强制审批 | 与现有 `McpAgentTool` 一致经 `ToolGateway` 6.5 门；预览接口与运行装配调用同一 `McpToolAdmission` + 白名单过滤器 | ① V2 勾选 1/3 个 MCP 工具时 `Toolkit` 仅注册该 1 个；② V2 空集 `[]` 注册 0 个；③ 重探测升危后 `ANALYST` 立即失去该工具 |

---

### 表 2：蓝图字段 → 运行持久化 → 摘要协议 → 消费代码 → 恢复/分叉行为映射表（关闭 P1-1 & P1-2）

蓝图启动统一走单一公共端口 **`BlueprintRunLauncher`**（位于 `dev.workbench.planning`，由 `orchestration.RunService` 实现，复用 `RunCreationStore` 与 `PlanService`），单事务原子落库，提交后仅由 `RunService` 派发一次。

| 蓝图字段（表/列） | 运行期持久化落点 | 摘要协议归属 | 运行期消费代码 | 恢复 / What-If 分叉 / 迭代行为 |
|---|---|---|---|---|
| `workflow_blueprint_versions` (`blueprint_id`, `version`, `graph_sha256`) | 新增 `workflow_plans.source_blueprint_id`、`source_blueprint_version`、`source_blueprint_sha256`；幂等表 `workflow_blueprint_launches(id, owner_scope_key, client_request_id, blueprint_id, version, run_id, created_at)` | `workflow-graph-v9`（仅在存在边契约或蓝图来源时启用，历史 `v1..v8` 逐字节不变） | `BlueprintLaunchService` 写入、`ExecutionView` 展示来源徽标、`RunForkService` 透传来源引用 | 恢复/分叉/迭代保留源蓝图版本只读引用，原蓝图后续编辑或归档不影响历史运行 |
| `required_scope` (`TEXT_ONLY` / `WORKSPACE_READ_ONLY` / `WORKSPACE_WRITE_AUTHORIZED`) | `workflow_plans.scope_code`（扩展 `CandidateRunPlan v2` 显式携带 `scope`，不再只从 `writeEnabled` 二选一） | `workflow-graph-v9` `scope` 字段 | `PlanInitializationWriter` + `PlanExecutionGuard` + `WorkflowNodeSettler` | `TEXT_ONLY` 蓝图允许无工作区启动；含写节点强制校验 `writeEnabled == true` |
| `max_attempts` (`1..5`，默认 `2`) | `workflow_plans.max_attempts`（扩展 `CandidateRunPlan v2` 显式传入，不再写死 `2`） | `workflow-graph-v9` `maxAttempts` 字段 | `WorkflowNodeClaimer` + `PlanService.allowsReflectionAttempt` | 恢复与分叉完整继承源计划 `maxAttempts` |
| `nodes[].budget_json` (`maxModelCalls: 1..20`, `maxToolCalls: 0..20`) | `plan_nodes.max_node_model_calls`、`plan_nodes.max_node_tool_calls`（扩展 `CandidateRunPlan.Node` 携带 `WorkflowNodeBudget`，候选物化路径正式写入双库已有列） | `workflow-graph-v9` 节点预算段（与现有 v4 预算摘要兼容） | `WorkflowScheduler` / `RunControl` 单节点限额熔断 | 恢复/分叉从 `plan_nodes` 完整复制，受 H2/PG 现有 `CHECK` 约束保护 |
| `nodes[].model_override_json` (`mode`, `connectionId`) | 新增 `plan_nodes.model_override_json`（持久化最终生效的节点级覆盖） | `workflow-graph-v9` 节点覆盖段 | 模型优先级：`node.modelOverride` > `privateAgent.FIXED` > `launchRequest.model`；启动前按**最终生效模型组合**全量复核 BYOK 归属、宿主密钥资格与 `BudgetPricing`；执行时由 `AgentScopeExecutor` 读取 | 恢复与迭代沿用 `plan_nodes.model_override_json`；What-If 分叉允许显式覆写模型并重新验权与冻结新价格 |
| `nodes[].read_patterns_json` / `write_patterns_json` / `outputs_json` | 启动时在任务授权文件集内展开为具体路径，**再次执行 `PlanDraftConflictAnalyzer` 验证展开后写集互斥**，落入 `plan_node_specs` | `PlanNodeSpec.digest` + `workflow-graph-v9` | `PlanService.requireNodeSpec` + `WorkflowNodeClaimer.requireDisjointWriteSet` + `WorkflowNodeSettler.missingRequiredFiles` | 恢复/分叉复核当前工作区授权是否仍覆盖冻结的 `plan_node_specs` |
| `nodes[].breakpoint_before` 与 `edges[].breakpoint_on_handoff` | 归一为接收节点 UUID 集合，同事务写入 `workflow_plan_controls.breakpoints_json`（`mode` 同步初始化） | 不入图摘要（断点属运行态可调控制，与现有语义一致） | `WorkflowScheduler:480` 节点启动前挂起；汇聚节点上显式按「全部上游完成、接收节点启动前」生效 | 恢复/分叉默认不继承旧运行临时断点，仅从蓝图初始启动时载入预设断点 |
| `edges[].handoff_contract_json` (`expectedArtifacts`, `summaryHint`) | 新增 `plan_edge_contracts(run_id, from_node_id, to_node_id, contract_json, contract_sha256)` | `workflow-graph-v9` 边契约段 | 节点入参拼装时注入目标交接要求提示；V7-3 交接透视抽屉第二列展示契约对照 | 恢复与分叉完整复制 `plan_edge_contracts` |
| `revision_edges[]` (`reviewer`, `target`, `maxRevisions`) | `plan_revision_edges`（复用于既有 `PlanInitializationWriter.persistedRevisionEdges`） | `workflow-graph-v8/v9` 反思回边段 | `PlanService.triggerRevision` + `WorkflowNodeSettler` | 与现有反思回边恢复/分叉行为 100% 一致 |

> **节点数与校验硬限制**：蓝图发布与启动均严格强制 `1 <= nodes.size() <= 8`（与 `CandidateRunPlan:21` 一致）、`maxModelCalls ∈ [1, 20]`、`maxToolCalls ∈ [0, 20]`（与 H2/PG 现有 `CHECK` 约束一致）、写节点必须有直接下游且 **`workspaceRead == false`** 的独立 `REVIEWER`（与 `PlanExecutionGuard:103` 一致）。

---

### 表 3：交接尝试 → 权威表 → 模型调用证据 → 旧运行降级映射表（关闭 P1-6）

接口设计改为两步精确查询（支持同一条边在反思重试、恢复复用下的多次发生）：
- `GET /api/runs/{runId}/execution-view/handoff-edges/{fromNodeId}/{toNodeId}`：返回该边历次交接列表 `occurrences[]`（按时间倒序，每项含 `receiverAttemptId`、`receiverAttemptNo`、`senderAttemptId`、`sourceRunId`、`sourceKind`、`acceptedAt`）及默认选中最新一项的完整三列详情；支持 `?receiverAttemptId=...` 精确切换任意历史轮次。

| 透视列 | 数据项 | 真实权威表与主键关联 | 新运行行为（V7-3 起） | 旧运行 / 异常场景降级语义（绝不伪造） |
|---|---|---|---|---|
| **列 1 · 上游真实交付** | 上游节点产出、状态与来源运行 | `workflow_handoffs`（按 `receiver_attempt_id + dependency_node_id` 定位 `sender_attempt_id`、`source_run_id`）→ `workflow_attempts.agent_id` → **`agent_invocations.result`**（系统检查源走 `workflow_handoff_checks` → `workflow_checks`） | 精确展示该次 `senderAttemptId` 的产出正文；若 `sourceRunId != runId` 显式标出「跨运行恢复复用」及父运行链接 | 上游为 `SYSTEM_CHECK` 时展示检查结论与摘要；正文缺失时明确显示 `EMPTY_RESULT` |
| **列 1 · 工具与写入证据** | 工具调用与文件写回执 | `workflow_handoff_tool_evidence`（`receiver_attempt_id + dependency_node_id`）与 `workflow_handoff_write_evidence` | 列出该次交接携带的工具调用 ID、资源版本与文件 SHA-256 | 纯文本分析节点无工具证据时展示空列表并标明「无工具调用」 |
| **列 2 · 平台闸门与权限收窄** | 交接校验结论、契约、断点与**同尝试**上下游漏斗对照 | 校验结论来自 `StructuredHandoffExtractor` + `workflow_handoff_checks`；契约来自 `plan_edge_contracts`；上下游 `ToolFunnelView` 按 **`senderAttemptId` 与 `receiverAttemptId` 各自精确查询 `agent_assemblies`**（扩展 `ExecutionNodeDetailProjector` 支持按 `attemptId` 投影，不再默认取最新尝试） | 同屏标出「上游有、下游被平台剥离」的工具差集、原因编码、交接契约与该节点断点放行事件 | 历史运行缺 `agent_assemblies` 时该侧漏斗置 `null` 并提示「历史运行无装配快照」；缺 `plan_edge_contracts` 时契约栏显示「未声明边契约」 |
| **列 3 · 下游实际接收与上下文归因** | 该条边是否真的进入下游首次模型调用、压缩后状态与单边 Token | 新增 **`workflow_handoff_context_attributions`**（V7-3 迁移 `H2 V21 / PG V11`）：主键 `(receiver_attempt_id, dependency_node_id)`，记录 `run_id`、`model_call_id`、`attribution_status`、`raw_chars`、`injected_chars`、`estimated_tokens`、`excerpt_preview`（经 `JsonLeafMasker` 脱敏）；在 `ControlledModel` / `MultiTierContextCompactor` 最终构造首次模型请求时写入 | 精确呈现单边归因五态：`INJECTED_FULL`（完整注入）、`INJECTED_COMPACTED`（经 L1/L2/L3 摘要或卸载）、`ACCEPTED_NO_MODEL_CALL`（已认领落回执但模型调用前暂停/终止）、`PAYLOAD_PURGED`（载荷已被冷清理） | **旧运行显式标记 `LEGACY_ESTIMATE_ONLY`**：从下游首条 `model_call_payloads` 读回 `dependencies` 片段（若未截断/未清理）；`context_breakdown_json.HANDOFF` 明确标注为「整次模型调用交接总估算（双上游时无法拆分单边）」；若已被冷清理标为 `PAYLOAD_PURGED` |

---

## 六、数据库增量迁移设计（双库同步 · 零 `@Lob` · 完整复合外键）

> **迁移纪律**：H2 `V1~V18` 与 PG `V1~V8` 永久冻结；以下 `V19/V20/V21`（H2）与 `V9/V10/V11`（PG）按 V7-1 / V7-2 / V7-3 各自迭代随包交付，并分别在 H2 与 PostgreSQL 上验证从上一版本无损升级。

### 6.1 V7-1 迁移（H2 `V19__v7_private_agent_studio.sql` / PG `V9__v7_private_agent_studio.sql`）
1. 扩展 `private_agents` 与 `private_agent_versions`：
   - `spec_protocol VARCHAR(32) NOT NULL DEFAULT 'private-agent-v1'`（**显式判别 V1 与 V2，绝不靠 `"[]"` 猜测**）
   - `builtin_tools_json VARCHAR(1000) NOT NULL DEFAULT '[]'`
   - `mcp_tool_refs_json VARCHAR(4000) NOT NULL DEFAULT '[]'`
   - `default_budget_json VARCHAR(500)`
   - `prompt_sections_json CLOB`（PG 为 `TEXT`）
2. 扩展 `private_tools` 与 `private_tool_versions`：
   - `spec_protocol VARCHAR(32) NOT NULL DEFAULT 'private-tool-v1'`
   - `risk_level VARCHAR(16) NOT NULL DEFAULT 'LOW'`
   - `config_json CLOB`（PG 为 `TEXT`）
   - `secret_version INT`（可空，仅 L2 `HTTP` 工具引用加密凭据版本）
3. 新增 **`private_tool_secret_versions`**：
   - `tool_id VARCHAR(36) NOT NULL`、`secret_version INT NOT NULL`、`encrypted_secret_json CLOB/TEXT NOT NULL`、`secret_masked_summary VARCHAR(500)`、`created_at VARCHAR(40) NOT NULL`
   - `PRIMARY KEY (tool_id, secret_version)`、`FOREIGN KEY (tool_id) REFERENCES private_tools(id)`（支持凭据轮换而不破坏不可变工具版本摘要，且绝不进入配方导出）。

### 6.2 V7-2 迁移（H2 `V20__v7_workflow_blueprints.sql` / PG `V10__v7_workflow_blueprints.sql`）
1. **`workflow_blueprints`**：`id PK`、`owner_scope_key`、`name`、`description`、`status`（`DRAFT`/`PUBLISHED`/`ARCHIVED`）、`current_version`、`draft_graph_json`、`draft_sha256`、`created_at`、`updated_at`、`archived_at`；索引 `idx_workflow_blueprints_owner_updated (owner_scope_key, updated_at)`。
2. **`workflow_blueprint_versions`**：`PRIMARY KEY (blueprint_id, version)`、`FOREIGN KEY (blueprint_id) REFERENCES workflow_blueprints(id)`、`required_scope`、`max_attempts`（`CHECK (max_attempts BETWEEN 1 AND 5)`）、`graph_sha256`、`snapshot_json`（只读视图缓存；**规范化子表为唯一执行权威**）、`created_at`。
3. **`workflow_blueprint_nodes`**：`id PK`、`blueprint_id`、`version`、`sequence`、`node_key`、`label`、`semantic_role`、`agent_kind`、`definition_id`、`definition_version`、`read_patterns_json`、`write_patterns_json`、`outputs_json`、`budget_json`、`model_override_json`、`breakpoint_before`、`pos_x`、`pos_y`；
   - `FOREIGN KEY (blueprint_id, version) REFERENCES workflow_blueprint_versions(blueprint_id, version)`
   - `UNIQUE (blueprint_id, version, node_key)`。
4. **`workflow_blueprint_edges`**：`id PK`、`blueprint_id`、`version`、`from_node_key`、`to_node_key`、`handoff_contract_json`、`breakpoint_on_handoff`；
   - `UNIQUE (blueprint_id, version, from_node_key, to_node_key)`
   - `FOREIGN KEY (blueprint_id, version, from_node_key) REFERENCES workflow_blueprint_nodes(blueprint_id, version, node_key)`
   - `FOREIGN KEY (blueprint_id, version, to_node_key) REFERENCES workflow_blueprint_nodes(blueprint_id, version, node_key)`。
5. **`workflow_blueprint_revision_edges`**：`id PK`、`blueprint_id`、`version`、`reviewer_node_key`、`target_node_key`、`max_revisions`（`CHECK (max_revisions BETWEEN 1 AND 3)`）；
   - `UNIQUE (blueprint_id, version, reviewer_node_key)`
   - 两端均建复合外键引用 `workflow_blueprint_nodes(blueprint_id, version, node_key)`。
6. **运行关联与幂等表**：
   - `workflow_plans` 新增可空列：`source_blueprint_id VARCHAR(36)`、`source_blueprint_version INT`、`source_blueprint_sha256 VARCHAR(64)`；
   - `plan_nodes` 新增可空列：`model_override_json VARCHAR(500)`；
   - 新增 `plan_edge_contracts (run_id, from_node_id, to_node_id, contract_json, contract_sha256, PRIMARY KEY(run_id, from_node_id, to_node_id))`；
   - 新增 `workflow_blueprint_launches (id PK, owner_scope_key, client_request_id, blueprint_id, version, run_id, created_at)`，唯一约束 `UNIQUE (owner_scope_key, client_request_id)`（客户端重试返回原 `runId`，有意重复启动换新/留空 `client_request_id` 创建新运行）。

### 6.3 V7-3 迁移（H2 `V21__v7_handoff_context_attributions.sql` / PG `V11__v7_handoff_context_attributions.sql`）
- 新增 **`workflow_handoff_context_attributions`**：
  - `receiver_attempt_id VARCHAR(36) NOT NULL`、`dependency_node_id VARCHAR(36) NOT NULL`、`run_id VARCHAR(36) NOT NULL`、`model_call_id VARCHAR(36)`、`attribution_status VARCHAR(32) NOT NULL`、`raw_chars INT NOT NULL`、`injected_chars INT NOT NULL`、`estimated_tokens INT`、`excerpt_preview CLOB/TEXT`、`created_at VARCHAR(40) NOT NULL`
  - `PRIMARY KEY (receiver_attempt_id, dependency_node_id)`；索引 `idx_handoff_attr_run (run_id)`。
  - 冷数据保留策略：该表属于轻量元数据（`excerpt_preview` 限 1,000 字），与运行审计主干保持一致或在冷清理中按 `payloadDays` 可选归档；旧运行缺失记录时自动按表 3 降级为 `LEGACY_ESTIMATE_ONLY`。

---

## 七、REST API 契约、鉴权与分阶段校验证据

- **本地身份与 CSRF 口径**：严格复用 `AuthenticationFilter:54` 与 `SecurityConfiguration:107`——`!auth.initialized()` 时进入单机 `LOCAL` 归属模式；`auth.initialized()` 后强制登录会话 + 写请求 CSRF + `owner_scope_key` 严格隔离，跨用户引用统一返回 404。
- **分阶段可校验引用边界**：
  - **保存草稿 / 发布阶段**：仅校验当前用户已拥有的私有 Agent（发布时必须 `PUBLISHED`）、Skill、Tool 与 MCP 工具引用；不要求提前绑定工作区或运行期模型连接。
  - **启动阶段**：在单事务内额外校验目标 `workspaceId` 归属、授权目录/文件范围、展开后写集互斥、以及**最终生效模型组合**的 BYOK 连接归属、宿主密钥资格与 `BudgetPricing`。

| 方法与路径 | 关键并发 / 安全契约 |
|---|---|
| `POST /api/my/agents/draft`（扩展） | 支持 `idea` + 可选 `currentDraft` + `refinementFeedback`；AI 草稿放开 `CODER` 并经服务端角色-工具不变量过滤 |
| `POST /api/my/agents/preview-funnel` | 直接调用与运行期同源的 `EffectiveToolGrant` 解析器，返回授予列表、裁剪列表与逐工具 `McpToolDecision` |
| `GET /api/my/agents/{id}/versions/{v}/recipe?format=md\|json` | 只读导出不可变版本声明与 `specSha256`，严禁包含任何 `private_tool_secret_versions` 密文 |
| `POST /api/my/tools` / `PUT /api/my/tools/{id}`（扩展） | 兼容现有 `PUT /api/my/tools/{id}`；L2 `HTTP` 校验冻结 `origin`、`method`、`timeoutMs ≤ 30s`、`maxResponseBytes ≤ 256KB`，密文写入新 `secret_version` |
| `GET/POST /api/studio/blueprints`、`PUT /api/studio/blueprints/{id}` | `PUT` 使用条件 SQL 校验 `owner_scope_key` + `status != 'ARCHIVED'` + `expectedDraftSha256`（0 行返回 `409`） |
| `POST /api/studio/blueprints/validate` | 只读校验（无副作用）：同时跑结构冲突分析与蓝图业务规则（节点≤8、角色上限、独立无读权审查、反思回边） |
| `POST /api/studio/blueprints/{id}/publish` | 携带 `expectedDraftSha256`；事务内 **`SELECT ... FOR UPDATE` 锁蓝图行** → 复核未归档与摘要一致 → 分配 `current_version + 1` 并原子写入版本表与复合外键子表 |
| `POST /api/studio/blueprints/{id}/archive`、`GET .../versions` | 归档不删历史版本，且锁蓝图行与并发发布互斥 |
| `POST /api/studio/blueprints/{id}/versions/{v}/launch` | 支持可选 `clientRequestId` 幂等键；经单一公共端口 `BlueprintRunLauncher` 单事务物化 + 提交后派发 1 次，失败回滚 0 派发 |
| `GET /api/runs/{id}/execution-view/handoff-edges/{from}/{to}` | 枚举该边历次交接，支持 `?receiverAttemptId=` 精确选取，返回表 3 定义的三列真相与显式降级状态 |

---

## 八、分阶段实施与硬验收门禁（V7-1 / V7-2 / V7-3）

| 迭代包 | 迁移与代码范围 | 必须全部通过的实测验收用例（缺一不可） |
|---|---|---|
| **V7-1：私有 Agent 工坊 + 统一工具契约 + L1/L2 工具** | H2 `V19` + PG `V9`；`privateagent` 5 处 `CODER` 联动；`EffectiveToolGrant`；`AgentScopeExecutor` 混合装配；`ToolHttpRequestGuard` + `BoundedHttpBodyReader` + `HttpPrivateToolAdapter`；`ToolApprovalService` 绑定 `specSha256`；`/agents` 前端升级（`.ts`/`.tsx`） | 1. 私有 `CODER` 正常写入授权文件（触发审批单且副作用=1）、读集内非写集文件拒绝写入、有 `workspaceRead=true` 的 `REVIEWER` 不满足独立审查；<br>2. V2 显式 `[]` 授予 0 个内置/MCP 工具；旧 V1 版本向下兼容无损运行；<br>3. 工具更新/MCP 重探测升危/凭据轮换各自按预期生效且旧审批单不复用；<br>4. `HttpPrivateToolAdapterSecurityTest`：SSRF/回环/重定向全拒、512 KB 响应 256 KB 处截断、总超时生效、审批表/轨迹/异常/配方中解密 Header 出现次数 = 0；<br>5. 双库验证：H2 `V18→V19`（`LegacySchemaUpgradeIntegrationTest`）与 PG `V8→V9`（`WORKBENCH_PG_TEST=true`）+ 前端全套门禁 + 中英 1:1 |
| **V7-2：三栏拖拽工作室 + 工作流蓝图 + 公共启动物化** | H2 `V20` + PG `V10`；新增 `dev.workbench.studio`（入度 0）；`CandidateRunPlan v2` + `PlanGraphFingerprint v9` + `BlueprintRunLauncher`；ArchUnit 扩至 **9 条**；新增 `/studio` 三栏工作室（`src/types/studio.ts` + `src/api/studio.ts`） | 1. 并发与事务测试：并发 `PUT` 409 冲突、并发 `publish` 与 `archive` 行锁互斥、同 `clientRequestId` 重试返回原 `runId`、有意重复启动建新运行、启动事务回滚 0 派发；<br>2. 蓝图执行闭环：启动展开后写集重叠拦截、`TEXT_ONLY` 启动、单节点预算/模型覆盖/预设断点从运行表读回并实际生效、跨用户引用全部 404；<br>3. `ArchitectureGuardTest` **9/9**（反向依赖 `studio` 必失败）；双库 `V19→V20` / `V9→V10` 含复合外键约束验证；前端拖拽/连线/冲突高亮/发布启动测试通过 |
| **V7-3：按尝试精确归因的交接三列透视** | H2 `V21` + PG `V11`（`workflow_handoff_context_attributions`）；`ControlledModel`/`MultiTierContextCompactor` 写入单边归因；`ExecutionNodeDetailProjector` 按 `attemptId` 投影漏斗；`HandoffEdgeProjector`；`RunFlowGraph` + `HandoffEdgeDrawer.tsx` | 1. 五种高难运行场景端到端集成测试：双上游汇聚（两单边独立归因、不重复计全段 Token）、反思第 2 轮切换轮次、父运行恢复复用节点、已认领但未调模型（`ACCEPTED_NO_MODEL_CALL`）、载荷被冷清理（`PAYLOAD_PURGED`）及旧运行（`LEGACY_ESTIMATE_ONLY`）；<br>2. 前端组件测试：点击边打开三列抽屉、轮次切换、缺失数据诚实降级展示；<br>3. 双库 `V20→V21` / `V10→V11` + 洁净 LF 副本全量门禁 + 独立第三方复审签收 |
