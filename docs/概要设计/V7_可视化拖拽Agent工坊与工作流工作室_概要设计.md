# V7 可视化拖拽 Agent 工坊与工作流工作室 · 概要设计（v2.3 终审修订版）

> **文档状态**：待复审。v2.3 修订凭据轮换、HTTP 发送、载荷清理和系统检查接收四项契约。第八章列出实施后的验收门禁。<br>
> **适用项目**：Glass-Box Agent Studio（单机开源玻璃盒多 Agent 可视化与调试工作台）  
> **代码基线**：`master @ ae3b095`（v2.2 终审所用提交）。<br>
> **修订时间**：2026-11-29<br>
> **前置演进备忘**：[V7_可视化拖拽Agent工坊与工作流工作室_演进方向.md](./V7_可视化拖拽Agent工坊与工作流工作室_演进方向.md)

---

## 一、定位红线与核心设计原则

V7 将平台从 **「透明看多 Agent 怎么跑」** 升级为 **「可视化亲手搭多 Agent 怎么跑」**，必须严守 **5 条不可妥协红线**：

1. **单机透明学习与调试工作台定位不变**：不做多租户 SaaS、企业 IAM/OIDC 或微服务拆分；保持单体 Spring Boot 3.5 + Java 21 + React 19/TypeScript + H2/PG 双库轻量运行形态。
2. **声明 ≠ 授权，且执行期与预览共用同一份能力契约**：用户自定义 Agent、工具与蓝图**只能收窄、绝不能扩大**权限；预览页、工具注册、`ToolGateway` 与 Gate 5.5 审批全部消费同一份服务端 `EffectiveToolGrant` 契约，杜绝「预览比实际窄」或「页面承诺审批而运行未挂起」。
3. **唯一主力执行引擎与单一启动事务**：蓝图启动必须经由唯一公共启动入口在单事务内完成物化与一次提交后派发，100% 交由 `WorkflowScheduler` 执行，严禁平行执行器与重复物化。
4. **受控出站与凭据隔离**。禁止宿主机 `eval` 和任意 shell。L2 HTTP 在 `framework.outbound` 中使用已有 OkHttp 5.3.2。DNS 预校验、连接和响应读完共用同一截止时间。套接字固定到已校验地址，每次发送都在网络拦截器复核对端与授权，再注入凭据。响应上限 256 KB，日志、轨迹及审批材料均不得包含解密凭据。
5. **工程与迁移纪律**：H2 `V1~V18` 与 PG `V1~V8` 永久冻结；主代码零 `@Lob`、零旧时间 API；前端零 `dangerouslySetInnerHTML`、中英 i18n 1:1；`ArchitectureGuardTest` 由现有 **7 条**扩展至 **8 条独立 `@ArchTest`**（新增 `noPackageMayDependOnStudio`、扩展纯层禁止清单，并在规则 7 中同步收口 `HttpClient` 与 `OkHttpClient` 创建点仅限 `dev.workbench.framework.outbound..`）。

---

## 二、当前现状与差距分析（对照真实源码核实）

### 2.1 现有可复用底座（事实精确核对）

| 能力域 | 现有真实类、表与接口 | 已具备的真实能力与精确边界 |
|---|---|---|
| **私有组件管理** | `dev.workbench.privateagent.*`（`PrivateComponentController` `/api/my/skills`、`/api/my/tools`、`PUT /api/my/tools/{id}`、`/api/my/agents`、`POST /api/my/agents/draft`）；表 `private_skills` / `private_skill_versions`、`private_tools` / `private_tool_versions`、`private_agents`（存 `skill_refs_json`/`tool_refs_json`）/ `private_agent_versions`（存不可变 `components_json` + `spec_sha256`） | 支持草稿 → 发布不可变版本 → 归档；通过 `AgentDefinitionRef("pa-" + id, version)` 接入 `AgentDefinitionCatalog`；`privateagent` 实际依赖 `{domain, framework, infrastructure, modelconnection, persistence}`（含 `PrivateAgentDraftService:39` 对 `modelconnection` 的依赖） |
| **MCP 与风险审批** | `UserMcpServerEntity` / `UserMcpToolEntity`（`V10`）、`McpToolProvider`、`McpToolAdmission`、`ConservativeToolRiskPolicy`、`ToolApprovalService`、表 `tool_approval_requests`（`V8__tool_approval_interrupts.sql:2`） | `McpToolProvider.bindingsForRun()` 返回任务所有者启用的**全部** MCP 工具，仅按角色和风险过滤；`ConservativeToolRiskPolicy:33` 对常规授权写入评为 `MEDIUM`；`tool_approval_requests` 仅存 `tool_name`、`tool_version`、`original_args_json`、`edited_args_json`，尚无工具规格摘要列；`ToolApprovalService.latestReusable:217` 按 `(runId, nodeId, toolName, originalArgsJson)` 复用，未校验私有工具摘要 |
| **图校验、摘要与候选修订** | `PlanDraftValidationController`（`POST /api/plans/validate-draft`，**仅当请求带 `input != null` 时才运行完整 `PlanCandidateValidator` 业务规则**）、`PlanDraftConflictAnalyzer`、`PlanGraphFingerprint`（**v1–v8**）、`PlanCandidateDialog`、`PlanCandidateConfirmationService`、`RunForkService`（`RunForkService.java:321` 目前仍按 `new CandidateRunPlan(1, ...)` 重建计划） | `CandidateRunPlan` 节点上限为 8（`CandidateRunPlan:21`）；`workflow_plans` 双库已有 `scope_type`（受 `workflow_plan_scope_v3` 约束：`TEXT_ONLY` 要求 `authorization_sha256 IS NULL`，工作区范围要求非空）与 `max_attempts CHECK(max_attempts BETWEEN 1 AND 2)`（与 `WorkflowTemplate.java:28` 一致）；`plan_nodes` 双库已建 `max_node_model_calls`（1..20）与 `max_node_tool_calls`（0..20）列及约束 |
| **运行调度与既有连线能力** | `WorkflowScheduler`（断点匹配节点 UUID，`WorkflowScheduler:480`）、`RunLockRegistry`（64 槽按 `runId` 分段）、`WorkflowNodeClaimer`（模型调用前落 `workflow_handoffs` 与 `workflow_handoff_checks`）、`WorkflowExecutionQueries.HANDOFFS:159`（通过 `sender_attempt_id -> WorkflowAttemptEntity -> PlanNodeEntity -> AgentInvocationEntity` 解析同运行及 `parentId + sourceAgentId` 跨运行复用来源）、`StructuredHandoffExtractor`、`RunDetailPage` / `NodeInspector` | `workflow_handoffs` 表本身无 `source_run_id` 列，来源运行由 `WorkflowExecutionQueries.HANDOFFS:159` 关联解析；`ExecutionNodeDetailProjector:158` 默认取节点最近一次含装配快照的尝试；`ContextSegmentEstimator:83` 的 `HANDOFF` 是整次模型调用汇总估算，双上游汇聚时无法拆到单边 |
| **双库迁移与测试基线** | H2 `V1~V18`（现有 `LegacySchemaUpgradeIntegrationTest` 从 `V1` 基线升级验证），PG `V1~V8`（`PostgresPgVectorIntegrationTest` 在 `WORKBENCH_PG_TEST=true` 下验证）；`AuthenticationFilter` 在 `!auth.initialized()` 时保留 `LOCAL` 模式 | V7 新增迁移（H2 `V19/V20/V21`、PG `V9/V10/V11`）均为待实施设计，须新增专项 `V18→V19/V20/V21`（H2）与 `V8→V9/V10/V11`（PG）升级测试 |

### 2.2 V7 真正新增的价值与 6 大待补齐缺口

| 编号 | 精确缺口（对应源码位置） | V7 新增价值 |
|---|---|---|
| **GAP-1** | 私有 `CODER` 在 **7 处**受限：`PrivateAgentService:40`、`PrivateAgentDraftService:30`、`PrivateAgentCatalog:88`（非 `SEARCH` 工具一律映射为 `WORKSPACE_READ`）、`AgentAssemblyPlanner:110`（私有工具一律校验只读映射）、`PlanCandidateValidator:507`、`AgentToolRegistry:72`（仅从 `authorizedPaths` 过滤读/搜）及 `PlanExecutionGuard:103`（独立审查要求直接下游 `REVIEWER` 且 **`workspaceRead == false`**） | 打通受控私有 `CODER` 全 7 处链路，声明、装配快照与执行注册共用统一 `EffectiveToolGrant`，同时坚守写白名单、独立无读权审查与 Gate 5.5 硬约束 |
| **GAP-2** | 私有 Agent 无法在单一版本中显式声明「内置工具 + 私有工具 + MCP 子集 + 默认预算 + 结构化 Prompt」，且内置与私有工具目前是二选一装配（`AgentScopeExecutor:264`） | 建立 `private-agent-v2` 显式协议与统一混合装配契约（V2 显式空白名单授予 0 项），提供多轮 AI Prompt 工坊、版本 Diff 与无密钥配方文件视图 |
| **GAP-3** | `PrivateToolConfigService:29` 仅支持 `READ`/`SEARCH`；无受控 L1 `WRITE` 与 L2 `HTTP` 工具；`OutboundUrlGuard` 尚无带查询串的受控工具请求契约，现有 HTTP 读取用 `ofString()` 无流式字节限流；`tool_approval_requests` 缺 `tool_spec_sha256` 持久列 | 补齐 L1 受控单文件写与 L2 受控 HTTP 工具（角色准入 + `framework.outbound` 专用守卫 + 流式 256 KB 限流 + 审批边界外注密 + 审批表绑定工具摘要） |
| **GAP-4** | `PlanComposerCanvas` 仅附着单次候选弹窗，无跨任务可复用、可版本化的多 Agent 工作流蓝图与三栏拖拽工作室 | 新增 `dev.workbench.studio` 蓝图域与 `/studio` 三栏拖拽工作室，支持版本发布、复合外键约束与一键按工作区动态展开并启动 |
| **GAP-5** | `CandidateRunPlan` 缺少 `scopeType`、`maxAttempts`、节点预算、节点模型覆盖、边交接契约与蓝图来源绑定；`RunForkService:321` 仅重建 `CandidateRunPlan v1` | 扩展 `CandidateRunPlan v2`、`PlanGraphFingerprint v9` 与 `RunForkService`，经单一公共启动入口落库并交由 `WorkflowScheduler` 执行 |
| **GAP-6** | 运行态点边仅能看下游节点过滤后的回执，无法按精确尝试对比上下游漏斗，也无法归因单条边在多上游/反思/复用/未调模型/冷清理场景下是否真的进入某次模型调用 | 按接收方类型定位权威回执，三列抽屉分别展示 Agent 的单边归因或系统检查的冻结输入，并标明证据缺失情况 |

---

## 三、建设目标、范围边界与关键拍板

### 3.1 核心目标
1. **AI Prompt 工坊与统一能力装配（V7-1）**：多轮 AI 梳理结构化 Prompt → 审核发布 `private-agent-v2` → 一站式勾选 Skill / 内置工具 / L1 声明式工具（含受控 `WRITE`）/ L2 受控 `HTTP` 工具 / MCP 子集 + 默认预算 → 实时预览与运行期完全同源的「预期工具权限漏斗」。
2. **三栏拖拽工作室与可复用工作流蓝图（V7-2）**：左资产库拖拽 + 中 React Flow 画布（实线交接边 + 虚线反思回边 + 实时冲突标红）+ 右节点/连线双态检查器 → 行锁发布不可变蓝图版本 → 按目标工作区动态解析路径并二次验冲突 → 单事务物化启动 `WorkflowScheduler`。
3. **交接三列透视（V7-3）**。点击边可切换接收轮次。Agent 接收时展示上游交付、平台校验与单边模型输入；系统检查接收时展示上游来源、检查认领时冻结的输入摘要和本轮检查结论。

### 3.2 非目标与 5 项明确拍板
- **非目标**：不做宿主机脚本 `eval`/任意 shell；不做 L3 Docker 脚本工具；不做嵌套子工作流；不建第二套执行引擎。
- **拍板 1（路径模式与写集复核）**：蓝图保存相对路径/Glob 模式；启动时按目标工作区授权文件展开为具体路径，展开后**必须再次运行 `PlanDraftConflictAnalyzer`** 验证真实写集互斥，越权或写模式匹配为空直接阻断。
- **拍板 2（`semantic_role` 与独立审查语义）**：蓝图节点 `semantic_role`（`COORDINATOR` / `WORKER` / `REVIEWER`）**仅用于画布视觉分组**；一切权限与独立审查判定严格以绑定 Agent 版本的真实 `AgentRole` 为准，且满足独立审查的 `REVIEWER` 必须同时满足 **`workspaceRead == false`**（与 `PlanExecutionGuard:103` 100% 一致）。
- **拍板 3（`max_attempts` 与现有库表对齐）**：蓝图 `max_attempts` 取值范围严格对齐现有 `workflow_plans` 与 `WorkflowTemplate:28` 的 **`1..2`**（默认 `2`），无需破坏既有基线 `CHECK` 约束；反思修订循环继续由独立的 `revision_edges.max_revisions ∈ [1, 3]` 控制。
- **拍板 4（边断点首期语义）**：鉴于 `workflow_plan_controls` 与 `WorkflowScheduler:480` 按节点 UUID 触发断点，V7-2 将连线 `breakpoint_on_handoff` 显式归一为接收节点的 `breakpointBefore`（汇聚节点上语义为「全部直接上游完成、本节点启动前暂停」），前端检查器与验收用例如实说明该语义，不做隐式伪装。
- **拍板 5（本地身份模式继承）**：`/api/studio/**` 与新增 `/api/my/**` 端点严格继承现有 `AuthenticationFilter:54` 与 `SecurityConfiguration:107` 策略——未初始化单机模式归属 `LOCAL`（受 `LocalOriginFilter` 保护），初始化账号后强制登录态 + 写请求 CSRF + `owner_scope_key` 严格隔离。

---

## 四、总体架构与 ArchUnit 8 规边界设计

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
        PL["dev.workbench.planning\nBlueprintRunLauncher端口 · PlanService · RunForkService · PlanGraphFingerprint v9"]
        OR["dev.workbench.orchestration\nRunService(实现BlueprintRunLauncher) · WorkflowScheduler"]
        DL["dev.workbench.delivery\nHandoffEdgeProjector"]
    end

    subgraph CORE["受控内核与基础设施"]
        FW["dev.workbench.framework\nEffectiveToolGrant · ToolGateway · ToolHttpRequestGuard · PinnedOutboundHttpClient · BoundedHttpBodyReader · JsonLeafMasker"]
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

### 4.2 ArchUnit 规则升级（7 条 → 8 条）与职责边界
- 现有 `ArchitectureGuardTest` 含 **7 条** `@ArchTest`；V7-2 同步升级为 **8 条独立 `@ArchTest`**：
  - **新增规则 8（`noPackageMayDependOnStudio`）**：`dev.workbench.studio..` 之外的任何类禁止依赖 `dev.workbench.studio..`（用可失败测试硬保证 `in-degree(studio) == 0`）。
  - **扩展既有纯层规则**：将 `"dev.workbench.studio.."` 加入 `domainMustStayPure` 与 `frameworkMustNotDependOnBusinessOrPersistence` 禁止清单。
- 运行内核若需要读取边契约，只依赖 `dev.workbench.framework.workflow.plan` 的纯值对象（`PlanEdgeContract`），绝不反向 `import dev.workbench.studio`。
- 明确验收口径：ArchUnit 规则 7（`httpClientCreationOnlyInsideOutboundAdapters`）同步扩展约束 `java.net.http.HttpClient` 与 `okhttp3.OkHttpClient`（含 `OkHttpClient.Builder`）仅允许在 `dev.workbench.framework.outbound..` 内构造；L2 HTTP 的 URL 冻结、角色拦截、单次 DNS 校验与套接字层 IP 固定（防重绑定）、`Proxy.NO_PROXY`、禁重定向、256 KB 流式截断、端到端总超时与凭据零泄露必须由专用行为测试 `HttpPrivateToolAdapterSecurityTest` 逐项验证。

---

## 五、核心签收映射表（三张端到端契约表）

### 表 1：工具声明 → 实际执行授权 → Gate 5.5 审批闭环映射表

所有预览、装配快照（`PrivateAgentCatalog` + `AgentAssemblyPlanner`）、实际注册（`AgentScopeExecutor` + `AgentToolRegistry`）、`beforeTool` 与 Gate 5.5 审批**共用同一份服务端不可变值对象 `EffectiveToolGrant`**（位于 `dev.workbench.framework.tool`）：  
`record EffectiveToolGrant(String exposedName, ToolKind kind, String sourceKind, String sourceId, int sourceVersion, String specSha256, ToolEffect effect, ToolRiskLevel minimumRiskLevel, List<String> allowedPaths, List<String> allowedExtensions)`。

> **`private-tool-v2` 规范摘要（`specSha256`）定义**：对规范化 JSON 串 `{specProtocol, toolId, name, description, executorKind, riskLevel, fileExtensions, configJson(normalized: origin, method, pathTemplate, allowedQueryKeys, allowedPathPatterns, maxBytes, timeoutMs, maxResponseBytes), secretVersion}` 计算 SHA-256。轮换生成包含新 `secretVersion` 的工具版本及摘要。已发布的旧版本保留原摘要，凭据能否继续使用由下方的运行时检查决定。

| 工具来源 | 声明落点、角色准入与协议判别 | 执行期实际注册与权限裁剪代码 | 风险与 Gate 5.5 审批持久化绑定 | 必测失败用例 |
|---|---|---|---|---|
| **内置受控工具** (`WORKSPACE_READ`/`SEARCH`/`WRITE` 等) | `private_agent_versions.spec_protocol == 'private-agent-v2'` 时读取 `builtin_tools_json`（空 `[]` 授 0 项）；`v1` 保持旧推导；`WORKSPACE_WRITE` 仅允许 `CODER` | `AgentScopeExecutor` 改为**统一混合装配**（内置 + 私有 + MCP 同存于同一 `Toolkit`，不再二选一）；`WORKSPACE_WRITE` 受 `context.writePaths()` 约束 | 经 `ToolRiskContext` 传入 `minimumRiskLevel`；最终风险 = `max(policyRisk, grant.minimumRiskLevel())` | V2 显式 `builtin_tools_json=[]` 时 `Toolkit` 注册 0 个内置工具；`ANALYST`/`REVIEWER` 声明 `WRITE` 在发布与装配双阶段被拒 |
| **L1 声明式私有工具** (`READ` / `SEARCH` / `WRITE`) | `private_tools` / `private_tool_versions`（`spec_protocol = 'private-tool-v2'`、`executor_kind`、`file_extensions_json`、`config_json.allowedPathPatterns`、`risk_level`、`spec_sha256`）；`WRITE` 仅允许 `CODER` | 打通 `PrivateAgentCatalog:88` + `AgentAssemblyPlanner:110` + `AgentToolRegistry.assemblePrivate()` 全链路：**`WRITE` 使用 `context.writePaths()`（绝不用 `authorizedPaths`）** 与任务授权、扩展名、`allowedPathPatterns` 求三重交集，保留 `expectedSha256` 乐观锁；`editedValidate` 对改参后路径重新跑完整三重交集 | `WRITE` 服务端强制 `minimumRiskLevel = HIGH`（忽略前端降级）；**`tool_approval_requests` 新增 `tool_spec_sha256` 与 `final_args_sha256` 两列**，`ToolApprovalService.latestReusable:217` 同步比对 `(runId, nodeId, toolName, toolVersion, toolSpecSha256, originalArgsJson)`，工具升级或改配即刻失效旧审批 | ① 私有 `CODER` 正常写入授权文件并触发审批单且仅写 1 次；② 仅在读集不在写集的文件拒绝写入；③ 人工改参越界被 `editedValidate` 拦截；④ 更新工具版本或配置后旧审批单不复用 |
| **L2 受控 HTTP 工具**（GET / POST / PUT） | 工具版本冻结 `origin`（无 userinfo、query、fragment）、`method`、`pathTemplate`、`allowedQueryKeys`、`timeoutMs`（≤30 秒）、`maxResponseBytes`（≤256 KB）及可空 `secret_version`。发布、预览和装配执行同一角色规则。REVIEWER 全禁，ANALYST 仅准 LOW 只读 GET，CODER 可用 GET/POST/PUT。 | `ToolHttpRequestGuard` 按 URI 组件编码参数，冻结目标 origin；`PinnedOutboundHttpClient` 按下述发送契约固定地址并复核真实连接，`BoundedHttpBodyReader` 按实际读取字节限流。 | POST、PUT 和所有写语义操作强制 HIGH。经过 Gate 5.5 后，携密请求仍须通过当前凭据版本及最终发送检查。 | 覆盖角色拒绝、路径或查询越界、禁回环、拒重定向、预解析超时、池内连接、响应超限、轮换后恢复及解密凭据零泄露。见第八章 V7-1。 |
| **外部 MCP 工具子集** (`mcp::<slug>::<name>`) | `private_agent_versions.mcp_tool_refs_json` 固定 `{serverId, serverSlug, toolName, pinnedSchemaSha256, pinnedRiskLevel}`；`v2` 显式 `[]` 授 0 项，`v1` 维持旧行为 | `McpToolProvider.bindingsForRun(runId, pinnedRefs)` 按白名单精确筛选，再过 `McpToolAdmission.decide(role, currentRisk)`；重探测漂移策略：工具禁用/删除 → 立即拒装（`MCP_TOOL_UNAVAILABLE`）；风险升为 `HIGH` → 立即强制 Gate 5.5 或对 `ANALYST` 剥离；`schemaSha256` 漂移 → 漏斗标 `SCHEMA_DRIFTED` 且强制审批 | 与现有 `McpAgentTool` 一致经 `ToolGateway` 6.5 门；`tool_approval_requests.tool_spec_sha256` 记入当前 `schemaSha256`，漂移后不复用旧审批；预览接口与运行装配调用同一过滤器 | ① V2 勾选 1/3 个 MCP 工具时 `Toolkit` 仅注册该 1 个；② V2 空集 `[]` 注册 0 个；③ 重探测升危后 `ANALYST` 立即失去该工具；④ schema 漂移后触发新审批 |

#### 审批决定与凭据轮换

- 新建 V2 审批单时记录服务端解析出的 `tool_spec_sha256`。批准时在同一次 `decideIfPending` 条件更新中写入动作和 `final_args_sha256`，改参批准同时写入编辑参数。普通批准取原参，改参批准取编辑后的参数；对实际执行的 JSON 采用同一规范化编码（UTF-8、对象键稳定排序、数组保序、拒绝重复键）计算摘要。待审、拒绝和未经批准即过期的记录无生效参数摘要。
- Gate 5.5 复用批准须匹配运行、节点、工具名、版本、规格摘要与原参。取回批准参数后重新计算最终摘要并复核当前授权，改参仍走 `editedValidate`。摘要不符或 V2 请求命中摘要为空的历史批准单时，重新审批。
- 携密工具在审批复用和最终发送时都要检查冻结的 `(tool_id, secret_version)` 在当前所有者下存在且 `revoked_at IS NULL`。轮换在同一事务撤销旧凭据、创建新凭据并发布引用它的新工具版本。旧 Agent、暂停运行或等待中的审批若仍引用旧版本，返回 `CREDENTIAL_VERSION_REVOKED`，不解密、不发送。用户须显式选用新版本并按其风险重新授权。
- 单机进程中，轮换和携密发送共用按工具 ID 分配的读写锁。轮换持写锁至事务提交，发送持读锁，从查询有效性、解密直到网络拦截器的 `proceed` 返回响应头或失败。网络调用期间不持数据库事务。先取得许可的在途请求保留原结果；轮换提交后的发送必须看到撤销。锁等待计入出站总时限。

#### L2 HTTP 发送契约

1. 在 DNS 预校验前按单调时钟设置截止时间。使用有界解析工作池在剩余预算内调用一次 `HostResolver`，校验全部 A/AAAA 地址并强制禁回环，生成不可变 `ValidatedTarget(uri, host, pinnedAddresses)`。超时或队列已满立即结束。迟到的解析结果作废，解析任务无权发送。随后创建 OkHttp 调用，`callTimeout` 只取剩余时间，同一截止时间覆盖排队、TLS、等锁和响应读完。
2. 配置 `Proxy.NO_PROXY`、`followRedirects(false)` 和 `followSslRedirects(false)`。自定义 `Dns` 仅为冻结 host 返回已校验地址。请求 URL 保留原域名，沿用 Host、TLS SNI 和证书校验。初始请求不含解密凭据。
3. 最后一个 OkHttp **网络拦截器**在每次网络交换中核验请求 origin，并从 `chain.connection().socket().inetAddress` 取得真实对端，与本次冻结地址比对。新连接和池内复用连接均执行。连接缺失、地址不符、超时或授权失效均以 `IOException` 结束，不调用 `chain.proceed`。全部通过才按需解密、注入请求头并发送。安全拒绝不重试，含写语义的请求禁止自动重放。`EventListener.connectStart` 和 `connectionAcquired` 仅记录观测，不抛异常或操作客户端。
4. 以 `min(maxResponseBytes, 256 KB)` 限制响应内容，探测到超限即关闭响应并取消调用，返回明确的超限结果。审批表、轨迹、异常及配方均不得包含解密 Header。

---

### 表 2：蓝图字段 → 运行持久化 → 摘要协议 → 消费代码 → 恢复/分叉行为映射表

蓝图启动统一走单一公共端口 **`BlueprintRunLauncher`**（位于 `dev.workbench.planning`，由 `orchestration.RunService` 实现，复用 `RunCreationStore` 与 `PlanService`），单事务原子落库，提交后仅由 `RunService` 派发一次。`RunForkService:321` 同步升级为构建 `CandidateRunPlan v2`（保留下方全部扩展字段与 `workflow-graph-v9`）。

| 蓝图字段（表/列） | 运行期持久化落点（精确匹配真实表列） | 摘要协议归属 | 运行期消费代码 | 恢复 / What-If 分叉 / 迭代行为 |
|---|---|---|---|---|
| `workflow_blueprint_versions` (`blueprint_id`, `version`, `graph_sha256`) | 新增 `workflow_plans.source_blueprint_id`、`source_blueprint_version`、`source_blueprint_sha256`；幂等表 `workflow_blueprint_launches(id, owner_scope_key, client_request_id, request_sha256, blueprint_id, version, run_id, created_at)` | `workflow-graph-v9`（仅在存在边契约或蓝图来源时启用，历史 `v1..v8` 逐字节不变） | `BlueprintLaunchService` 写入（同 `client_request_id` 且同 `request_sha256` 返回原 `runId`；参数不同返回 `409 Conflict`）、`ExecutionView` 展示来源徽标、`RunForkService` 透传来源引用 | 恢复/分叉/迭代保留源蓝图版本只读引用，原蓝图后续编辑或归档不影响历史运行 |
| `required_scope` (`TEXT_ONLY` / `WORKSPACE_READ_ONLY` / `WORKSPACE_WRITE_AUTHORIZED`) | **`workflow_plans.scope_type`**（`V1__baseline.sql:1007` 现有列，严格遵守 `workflow_plan_scope_v3` 约束：`TEXT_ONLY` 时 `authorization_sha256 IS NULL`，工作区范围时非空）；扩展 `CandidateRunPlan v2` 显式携带 `scope` | `workflow-graph-v9` `scope` 字段 | `PlanInitializationWriter` + `PlanExecutionGuard` + `WorkflowNodeSettler` | `TEXT_ONLY` 蓝图允许无工作区启动；含写节点强制校验 `writeEnabled == true` |
| `max_attempts` (**`1..2`**，默认 `2`) | **`workflow_plans.max_attempts`**（精确匹配 `V1__baseline.sql:1009` `CHECK(max_attempts BETWEEN 1 AND 2)` 与 `WorkflowTemplate:28`）；扩展 `CandidateRunPlan v2` 显式传入 | `workflow-graph-v9` `maxAttempts` 字段 | `WorkflowNodeClaimer` + `PlanService.allowsReflectionAttempt` | 恢复与分叉通过 `RunForkService` 完整继承源计划 `maxAttempts` |
| `nodes[].budget_json` 与 `private_agent_versions.default_budget_json` (`maxModelCalls: 1..20`, `maxToolCalls: 0..20`) | **`plan_nodes.max_node_model_calls`、`plan_nodes.max_node_tool_calls`**（双库已有列与约束）；合并优先级：**`effectiveBudget = node.budgetJson` 非空字段覆盖 `privateAgent.defaultBudgetJson`，全空则走系统默认** | `workflow-graph-v9` 节点预算段（与现有 v4 预算摘要兼容） | `WorkflowScheduler` / `RunControl` 单节点限额熔断 | 恢复/分叉由 `RunForkService` 从 `plan_nodes` 完整复制，受 H2/PG 现有 `CHECK` 约束保护 |
| `nodes[].model_override_json` (`mode`, `connectionId`) | 新增 `plan_nodes.model_override_json`（持久化最终生效的节点级覆盖） | `workflow-graph-v9` 节点覆盖段 | 模型优先级：`node.modelOverride` > `privateAgent.FIXED` > `launchRequest.model`；启动前按**最终生效模型组合**全量复核 BYOK 归属、宿主密钥资格与 `BudgetPricing`；执行时由 `AgentScopeExecutor` 读取 | 恢复与迭代沿用 `plan_nodes.model_override_json`；What-If 分叉允许显式覆写模型并重新验权与冻结新价格 |
| `nodes[].read_patterns_json` / `write_patterns_json` / `outputs_json` | 启动时在任务授权文件集内展开为具体路径，**再次执行 `PlanDraftConflictAnalyzer` 验证展开后写集互斥**，落入 `plan_node_specs` | `PlanNodeSpec.digest` + `workflow-graph-v9` | `PlanService.requireNodeSpec` + `WorkflowNodeClaimer.requireDisjointWriteSet` + `WorkflowNodeSettler.missingRequiredFiles` | 恢复/分叉复核当前工作区授权是否仍覆盖冻结的 `plan_node_specs` |
| `nodes[].breakpoint_before` 与 `edges[].breakpoint_on_handoff` | 归一为接收节点 UUID 集合，同事务写入 `workflow_plan_controls.breakpoints_json`（`mode` 同步初始化） | 不入图摘要（断点属运行态可调控制，与现有语义一致） | `WorkflowScheduler:480` 节点启动前挂起；汇聚节点上显式按「全部上游完成、接收节点启动前」生效 | 恢复/分叉默认不继承旧运行临时断点，仅从蓝图初始启动时载入预设断点 |
| `edges[].handoff_contract_json` (`expectedArtifacts`, `summaryHint`) | 新增 `plan_edge_contracts(run_id, from_node_id, to_node_id, contract_json, contract_sha256)` | `workflow-graph-v9` 边契约段 | 节点入参拼装时注入目标交接要求提示；V7-3 交接透视抽屉第二列展示契约对照 | 恢复与分叉通过 `RunForkService` 完整复制 `plan_edge_contracts` |
| `revision_edges[]` (`reviewer`, `target`, `maxRevisions: 1..3`) | `plan_revision_edges`（复用于既有 `PlanInitializationWriter.persistedRevisionEdges`） | `workflow-graph-v8/v9` 反思回边段 | `PlanService.triggerRevision` + `WorkflowNodeSettler` | 与现有反思回边恢复/分叉行为 100% 一致 |

> **节点数与校验硬限制**：蓝图发布与启动均严格强制 `1 <= nodes.size() <= 8`（`CandidateRunPlan:21`）、`max_attempts ∈ [1, 2]`（`V1__baseline.sql:1009`）、`maxModelCalls ∈ [1, 20]`、`maxToolCalls ∈ [0, 20]`、写节点必须有直接下游且 **`workspaceRead == false`** 的独立 `REVIEWER`（`PlanExecutionGuard:103`）。

---

### 表 3：交接尝试 → 权威表 → 模型调用证据 → 旧运行降级映射表

交接发生记录按接收方区分。API 和画布使用相同的选择键。
- `GET /api/runs/{runId}/execution-view/handoff-edges/{fromNodeId}/{toNodeId}` 返回 `occurrences[]` 与最新一项的详情。每项包含 `receiverKind`（`AGENT` 或 `SYSTEM_CHECK`）、`receiverId`、`receiverAttemptNo`、`sourceKind`、`sourceRunId` 和 `acceptedAt`。来源按类型携带 `senderAttemptId` 或 `sourceCheckId`。按 `acceptedAt` 降序，同时间按 `receiverId` 稳定排序。
- 精选一轮用 `?receiverKind=...&receiverId=...`，两参数同时提供。缺一项返回 400，指定记录不属于当前所有者、运行及边返回 404。Agent 的 `receiverId` 取尝试 ID。系统检查取 `workflow_checks.id`，轮次与时间分别取 `attempt_no`、`started_at`。
- **系统检查接收**时按 `workflow_check_inputs(check_id, dependency_node_id)` 关联本轮检查，显示认领时冻结的 `source_kind`、`source_attempt_id` 或 `source_check_id`、`source_run_id`、`result_sha256` 及本轮检查状态和结论。上游正文可得时须核对冻结摘要，摘要不符仅显示原摘要并提示差异。接收侧工具漏斗、模型调用、Token 和压缩均显示「不适用」，不生成 Agent 尝试或上下文归因行。

> **Agent 接收时的归因与载荷证据**
> 1. Agent 认领时，在 `workflow_handoffs` 或 `workflow_handoff_checks` 写入接收回执的同一事务中，为每条依赖预插 `(receiver_attempt_id, dependency_node_id)`，记录 `ACCEPTED_NO_MODEL_CALL`、`model_call_id = NULL`、原文字符数和注入字符数 0。上游是系统检查时也走此步。
> 2. `ControlledModel` 完成首个请求的压缩和输入校验，在向模型适配器交付最终消息时按边写入 `model_call_id`、`injected_chars`、`estimated_tokens` 和脱敏后的 `excerpt_preview`（最多 1,000 字）。只更新尚未绑定调用的行，同一接收尝试的后续调用不得覆盖首调。按最终消息记录 `INJECTED_FULL`、`INJECTED_COMPACTED` 或 `DROPPED_BY_COMPACTION`。这是请求装配证据，供应商是否成功返回由调用状态单独展示。
> 3. `payloadAvailability` 与边归因分别返回。有载荷行展示 `AVAILABLE`；有逐调用清理凭证展示 `PAYLOAD_PURGED`；两者均无时，已绑定调用展示 `UNAVAILABLE` 并附已知调用状态，尚未调用展示 `NOT_APPLICABLE`。进行中、失败和取消的调用均可能没有载荷，查询不得根据缺行或保留天数推定清理。
> 4. 旧 Agent 运行缺归因行时展示 `LEGACY_ESTIMATE_ONLY`。能关联到具体调用时按同一规则报告载荷可用性；证据不足显示 `UNAVAILABLE`（原因未知）。保留整次 HANDOFF 估算的口径，不向单边分摊。迁移前已缺失的载荷不补造清理凭证。

| 透视列 | 数据项 | 真实权威表与主键关联（精确对应现有源码） | 新运行行为（V7-3 起） | 旧运行 / 异常场景降级语义（绝不伪造） |
|---|---|---|---|---|
| **列 1 · 上游真实交付** | 上游节点产出、状态与来源运行 | 复用 **`WorkflowExecutionQueries.HANDOFFS:159`** 真实关联：`workflow_handoffs (receiver_attempt_id, dependency_node_id)` → `sender_attempt_id` → `workflow_attempts(s)` → `plan_nodes(p)` → `agent_invocations(i)`（跨运行恢复复用通过 `p.run_id = current_run.parent_id AND d.source_agent_id = s.agent_id` 且 `d.node_key = p.node_key` 成立时取关联到的 `i.runId`；系统检查源走 `workflow_handoff_checks` → `workflow_checks`） | Agent 接收沿权威回执展示来源正文，系统检查接收沿冻结输入引用展示来源及其摘要；若 `sourceRunId != runId` 显式标出「跨运行恢复复用」及父运行链接 | 上游为 `SYSTEM_CHECK` 时展示检查结论与摘要；正文缺失时明确显示 `EMPTY_RESULT` |
| **列 1 · 工具与写入证据** | 工具调用与文件写回执 | `workflow_handoff_tool_evidence`（`receiver_attempt_id + dependency_node_id`）与 `workflow_handoff_write_evidence` | 列出该次交接附带的工具调用 ID、资源版本与文件 SHA-256 | 表记录为空时明确区分展示「该次交接未附带工具证据」（不再误断言为上游零工具调用） |
| **列 2 · 平台闸门与权限收窄** | 交接校验结论、契约、断点与**同尝试**上下游漏斗对照 | 校验结论来自 `StructuredHandoffExtractor` + `workflow_handoff_checks`；契约来自 `plan_edge_contracts`；Agent 两端的 `ToolFunnelView` 按 **`senderAttemptId` 与 Agent 接收方的 `receiverId`（尝试 ID） 各自精确查询 `agent_assemblies`**（扩展 `ExecutionNodeDetailProjector` 支持按 `attemptId` 投影） | 同屏标出「上游有、下游被平台剥离」的工具差集、原因编码、交接契约与该节点断点放行事件 | 系统检查一侧显示「不适用」；Agent 历史运行缺 `agent_assemblies` 时该侧漏斗置 `null` 并提示「历史运行无装配快照」；缺 `plan_edge_contracts` 时契约栏显示「未声明边契约」 |
| **列 3 · 下游实际接收与上下文归因** | 指定轮次接收的输入和单边注入情况 | Agent 查 `workflow_handoff_context_attributions(receiver_attempt_id, dependency_node_id)`；系统检查查 `workflow_check_inputs(check_id, dependency_node_id)` | Agent 分栏展示首调归因和 `payloadAvailability`；系统检查展示冻结摘要与检查结果，模型栏显示「不适用」 | 缺历史归因按第 4 步降级。仅展示能定位到具体调用的载荷片段，`context_breakdown_json.HANDOFF` 标为整次调用估算。 |

---

## 六、数据库增量迁移设计（双库同步 · 零 `@Lob` · 完整复合外键）

> **迁移纪律**：H2 `V1~V18` 与 PG `V1~V8` 永久冻结；以下 `V19/V20/V21`（H2）与 `V9/V10/V11`（PG）按 V7-1 / V7-2 / V7-3 各自迭代随包交付，并新增专项 `V18→V19/V20/V21`（H2）与 `V8→V9/V10/V11`（PG）升级集成测试。

### 6.1 V7-1 迁移（H2 `V19__v7_private_agent_studio.sql` / PG `V9__v7_private_agent_studio.sql`）
1. 扩展 `private_agents` 与 `private_agent_versions`：
   - `spec_protocol VARCHAR(32) NOT NULL DEFAULT 'private-agent-v1'`（显式判别 V1 与 V2，绝不靠 `"[]"` 猜测）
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
   - `tool_id VARCHAR(36) NOT NULL`、`secret_version INT NOT NULL`、`encrypted_secret_json CLOB/TEXT NOT NULL`、`secret_masked_summary VARCHAR(500)`、`created_at VARCHAR(40) NOT NULL`、`revoked_at VARCHAR(40)`（可空，记录撤销时间）。
   - 主键 `(tool_id, secret_version)`，`tool_id` 外键引用 `private_tools(id)`。按工具行锁串行分配版本。轮换事务撤销上一有效版本并写入新版本。凭据版本号不复用，历史密文及撤销记录均不得进入配方。
4. 扩展 **`tool_approval_requests`**（持久化审批工具身份）：
   - 新增可空列 `tool_spec_sha256 VARCHAR(64)`、`final_args_sha256 VARCHAR(64)`。前者随请求写入，后者随普通批准或改参批准在同一次条件更新中写入。历史行保留 NULL；V2 请求的复用校验见表 1。

### 6.2 V7-2 迁移（H2 `V20__v7_workflow_blueprints.sql` / PG `V10__v7_workflow_blueprints.sql`）
1. **`workflow_blueprints`**：`id PK`、`owner_scope_key`、`name`、`description`、`status`（`DRAFT`/`PUBLISHED`/`ARCHIVED`）、`current_version`、`draft_graph_json`、`draft_sha256`、`created_at`、`updated_at`、`archived_at`；索引 `idx_workflow_blueprints_owner_updated (owner_scope_key, updated_at)`。
2. **`workflow_blueprint_versions`**：`PRIMARY KEY (blueprint_id, version)`、`FOREIGN KEY (blueprint_id) REFERENCES workflow_blueprints(id)`、`required_scope`、`max_attempts`（**`CHECK (max_attempts BETWEEN 1 AND 2)`**，与 `workflow_plans` 一致）、`graph_sha256`、`snapshot_json`（只读视图缓存；规范化子表为唯一执行权威）、`created_at`。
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
   - `workflow_plans` 新增可空列：`source_blueprint_id VARCHAR(36)`、`source_blueprint_version INT`、`source_blueprint_sha256 VARCHAR(64)`（复用已有 `scope_type` 与 `max_attempts` 列）；
   - `plan_nodes` 新增可空列：`model_override_json VARCHAR(500)`（复用已有 `max_node_model_calls`、`max_node_tool_calls` 列）；
   - 新增 `plan_edge_contracts (run_id, from_node_id, to_node_id, contract_json, contract_sha256, PRIMARY KEY(run_id, from_node_id, to_node_id))`；
   - 新增 `workflow_blueprint_launches (id PK, owner_scope_key, client_request_id, request_sha256 VARCHAR(64) NOT NULL, blueprint_id, version, run_id, created_at)`，唯一约束 `UNIQUE (owner_scope_key, client_request_id)`（同键同 `request_sha256` 返回原 `runId`；同键异 `request_sha256` 返回 `409 Conflict`；有意重复启动换新/留空 `client_request_id` 创建新运行）。

### 6.3 V7-3 迁移（H2 `V21__v7_handoff_context_attributions.sql` / PG `V11__v7_handoff_context_attributions.sql`）
- 新增 **`workflow_handoff_context_attributions`**：
  - `receiver_attempt_id VARCHAR(36) NOT NULL`、`dependency_node_id VARCHAR(36) NOT NULL`、`run_id VARCHAR(36) NOT NULL`、`model_call_id VARCHAR(36)`、`attribution_status VARCHAR(32) NOT NULL`（`ACCEPTED_NO_MODEL_CALL` / `INJECTED_FULL` / `INJECTED_COMPACTED` / `DROPPED_BY_COMPACTION`）、`raw_chars INT NOT NULL`、`injected_chars INT NOT NULL`、`estimated_tokens INT`、`excerpt_preview CLOB/TEXT`、`created_at VARCHAR(40) NOT NULL`、`updated_at VARCHAR(40) NOT NULL`
  - `PRIMARY KEY (receiver_attempt_id, dependency_node_id)`；索引 `idx_handoff_attr_run (run_id)`。
  - 归因行随运行审计主干保留，`excerpt_preview` 限 1,000 字。系统检查接收始终使用现有 `workflow_check_inputs`。
- 同一迁移新增 **`model_call_payload_purges`**，列为 `model_call_id VARCHAR(36) PRIMARY KEY`、`run_id VARCHAR(36) NOT NULL`、`purged_at VARCHAR(40) NOT NULL`。按 `run_id` 建索引，随运行审计主干保留。只保存身份和时间，不引用会被删除的载荷行。
- `DataRetentionService` 沿用既有终态和截止时间等筛选条件，在同一清理事务内分批锁定实际载荷行，按 ID 条件删除；仅对删除行数为 1 的调用写清理凭证。删除或凭证写入失败均回滚，重复清理不产生新凭证。查询在同一读快照内按运行与调用 ID 读取载荷及凭证。双库使用相同语义。

---

## 七、REST API 契约、鉴权与分阶段校验证据

- **本地身份与 CSRF 口径**：严格复用 `AuthenticationFilter:54` 与 `SecurityConfiguration:107`——`!auth.initialized()` 时进入单机 `LOCAL` 归属模式；`auth.initialized()` 后强制登录会话 + 写请求 CSRF + `owner_scope_key` 严格隔离，跨用户引用统一返回 404。
- **分阶段可校验引用边界**：
  - **保存草稿 / 发布阶段**：仅校验当前用户已拥有的私有 Agent（发布时必须 `PUBLISHED`）、Skill、Tool 与 MCP 工具引用；不要求提前绑定工作区或运行期模型连接。
  - **启动阶段**：在单事务内额外校验目标 `workspaceId` 归属、授权目录/文件范围、展开后写集互斥、以及**最终生效模型组合**的 BYOK 连接归属、宿主密钥资格与 `BudgetPricing`。

| 方法与路径 | 关键并发 / 安全契约 |
|---|---|
| `POST /api/my/agents/draft`（扩展） | 支持 `idea` + 可选 `currentDraft` + `refinementFeedback`；AI 草稿放开 `CODER` 并经服务端角色-工具不变量过滤 |
| `POST /api/my/agents/preview-funnel` | 直接调用与运行期同源的 `EffectiveToolGrant` 解析器，返回授予列表、裁剪列表与逐工具 `McpToolDecision` / L2 HTTP 角色裁定 |
| `GET /api/my/agents/{id}/versions/{v}/recipe?format=md\|json` | 只读导出不可变版本声明与 `specSha256`，严禁包含任何 `private_tool_secret_versions` 密文 |
| `POST /api/my/tools` / `PUT /api/my/tools/{id}`（扩展） | 兼容现有 `PUT /api/my/tools/{id}`；L2 `HTTP` 校验冻结 `origin`、`method`、`timeoutMs ≤ 30s`、`maxResponseBytes ≤ 256KB`，轮换按表 1 在同一事务撤销旧凭据、发布引用新 `secret_version` 的工具版本并保存新 `specSha256` |
| `GET/POST /api/studio/blueprints`、`PUT /api/studio/blueprints/{id}` | `PUT` 使用条件 SQL 校验 `owner_scope_key` + `status != 'ARCHIVED'` + `expectedDraftSha256`（0 行返回 `409`） |
| `POST /api/studio/blueprints/validate` | 只读校验（无副作用）：同时跑结构冲突分析与蓝图业务规则（节点≤8、`maxAttempts ∈ [1,2]`、角色上限、独立无读权审查、反思回边） |
| `POST /api/studio/blueprints/{id}/publish` | 携带 `expectedDraftSha256`；事务内 **`SELECT ... FOR UPDATE` 锁蓝图行** → 复核未归档与摘要一致 → 分配 `current_version + 1` 并原子写入版本表与复合外键子表 |
| `POST /api/studio/blueprints/{id}/archive`、`GET .../versions` | 归档不删历史版本，且锁蓝图行与并发发布互斥 |
| `POST /api/studio/blueprints/{id}/versions/{v}/launch` | 支持可选 `clientRequestId` 幂等键（配合 `request_sha256` 校验，同键异参返回 `409`）；经单一公共端口 `BlueprintRunLauncher` 单事务物化 + 提交后派发 1 次，失败回滚 0 派发 |
| `GET /api/runs/{id}/execution-view/handoff-edges/{from}/{to}` | 支持 `receiverKind` 与 `receiverId` 成对选取一轮，按表 3 校验归属并返回 Agent 或系统检查详情。 |

---

## 八、分阶段实施与硬验收门禁（V7-1 / V7-2 / V7-3）

| 迭代包 | 迁移与代码范围 | 必须全部通过的实测验收用例（缺一不可） |
|---|---|---|
| **V7-1：私有 Agent 工坊 + 统一工具契约 + L1/L2 工具** | H2 `V19` + PG `V9`（含审批摘要与凭据撤销时间）；私有 `CODER` **7 处联动**（含 `PrivateAgentCatalog:88` 与 `AgentAssemblyPlanner:110`）；`EffectiveToolGrant`；`AgentScopeExecutor` 混合装配；`ToolHttpRequestGuard` + `PinnedOutboundHttpClient`（复用类路径 `okhttp3` 套接字层 IP 固定）+ `BoundedHttpBodyReader` + `HttpPrivateToolAdapter`；ArchUnit 规则 7 扩展约束 `OkHttpClient` 创建点；`ToolApprovalService` 持久化并校验 `tool_spec_sha256`；`/agents` 前端升级（`.ts`/`.tsx`） | 1. 私有 `CODER` 正常写入授权文件（触发审批单且副作用=1）、读集内非写集文件拒绝写入、有 `workspaceRead=true` 的 `REVIEWER` 不满足独立审查；<br>2. V2 显式 `[]` 授予 0 个内置/MCP 工具；旧 V1 版本向下兼容无损运行；<br>3. 工具版本、配置及 MCP schema/风险变更时复核授权；普通批准与改参批准分别核对实际参数摘要，执行下方「轮换与发送」验收；<br>4. `HttpPrivateToolAdapterSecurityTest` 覆盖 L2 角色矩阵、禁回环、禁重定向、512 KB 响应在 256 KB 上限中止及凭据零泄露，并验证下方的连接与超时断言；<br>5. 双库专项升级验证：H2 `V18→V19`（独立增量升级测试）与 PG `V8→V9`（`WORKBENCH_PG_TEST=true`）+ 前端全套门禁 + 中英 1:1 |
| **V7-2：三栏拖拽工作室 + 工作流蓝图 + 公共启动物化** | H2 `V20` + PG `V10`；新增 `dev.workbench.studio`（入度 0）；`CandidateRunPlan v2` + `PlanGraphFingerprint v9` + `BlueprintRunLauncher` + `RunForkService` 升级；ArchUnit 扩至 **8 条**；新增 `/studio` 三栏工作室（`src/types/studio.ts` + `src/api/studio.ts`） | 1. 并发与幂等测试：并发 `PUT` 409、并发 `publish`/`archive` 行锁互斥、同 `clientRequestId` 同参返回原 `runId`、同键异参返回 `409 Conflict`、有意重复启动建新运行、启动事务回滚 0 派发；<br>2. 蓝图执行与分叉闭环：启动展开后写集重叠拦截、`TEXT_ONLY` 启动（`scope_type='TEXT_ONLY'` 且 `authorization_sha256 IS NULL`）、`max_attempts ∈ [1,2]`、节点预算（含默认预算合并）/模型覆盖/预设断点从运行表读回并生效、`RunForkService` 完整保留 v2 字段与边契约、跨用户引用全部 404；<br>3. `ArchitectureGuardTest` **8/8**（反向依赖 `studio` 必失败）；双库专项 `V19→V20` / `V9→V10` 含复合外键约束验证；前端拖拽/连线/冲突高亮/发布启动测试通过 |
| **V7-3：交接三列透视** | H2 `V21` + PG `V11`（边归因与逐调用清理凭证）、Agent 认领和首调归因、系统检查输入投影、`DataRetentionService`、`ExecutionNodeDetailProjector`、`HandoffEdgeProjector`、`RunFlowGraph` 与 `HandoffEdgeDrawer.tsx` | 双上游分边归因、反思第 2 轮切换、父运行复用、已认领未调模型、整边裁剪、缺失工具证据及旧运行降级均经 API 与抽屉核对。执行下方「载荷与检查接收」验收，覆盖 H2 `V20→V21`、PG `V10→V11`，并保留洁净 LF 全量门禁及独立复审。 |

### 轮换与发送（V7-1）

- 在同一运行先批准 v1、暂停、轮换凭据，再恢复。按旧引用执行须返回 `CREDENTIAL_VERSION_REVOKED`，测试接收端 HTTP 请求增量为 0。显式选用新版本后按其风险重新批准，可收到一次正确请求。另覆盖批准后、最终发送前轮换，以及轮换事务回滚后旧授权仍有效。
- 用受控测试接收端分别验证新连接和池内复用连接，记录实际对端、Host/SNI 与 HTTP 请求增量，复用用例须确认连续两次取得同一连接。可控解析器的第二次解析返回不同地址，断言每次调用仅解析一次、套接字使用已校验 IP。实际对端不符时最终拦截器拒绝发送，HTTP 请求增量为 0；地址相符时两条路径均能发送。
- 让解析超过总预算后才返回，调用须按截止时间结束，迟到结果也不得触发发送。再验证预解析用掉部分预算后，慢响应只能使用剩余时间。超限响应关闭流，测试用凭据在审批、日志、轨迹、异常和配方中均无明文。

### 载荷与检查接收（V7-3）

- 对进行中、失败、取消和正常结束的调用分别读 API。前三种无载荷时显示 `UNAVAILABLE` 并保留已知调用状态；正常落库显示 `AVAILABLE`。实际清理后仅对应调用显示 `PAYLOAD_PURGED`，边归因摘要仍可读。模拟清理事务失败后载荷仍在且无凭证，重复清理凭证数不变，升级前无证据的缺行显示未知。
- 通过实际认领路径分别覆盖 Agent→系统检查、系统检查→Agent 以及上游为系统检查的检查输入。切换同一检查节点的两轮时，逐项核对冻结的来源 ID、运行 ID、输入摘要和检查结果。系统检查接收的抽屉显示模型归因「不适用」，数据库中无虚构尝试或归因行。跨运行或跨边的选择键返回 404。
