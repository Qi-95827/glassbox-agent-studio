# V7 可视化拖拽 Agent 工坊与工作流工作室 · 概要设计

> **文档类型**：正式概要设计（供独立架构评审与立项审批使用）  
> **适用项目**：Glass-Box Agent Studio（单机开源玻璃盒多 Agent 可视化与调试工作台）  
> **设计基线**：`master @ 433d458`（已完成 V0–V6 玻璃盒可视化、G-1/G-2/H-A/H-B 全系列收口、三轮独立复审签收，当前测试基线 **后端 944 / 前端 207 / ArchUnit 7 规**）  
> **撰写时间**：2026-11-28  
> **前置演进方向**：[V7_可视化拖拽Agent工坊与工作流工作室_演进方向.md](./V7_可视化拖拽Agent工坊与工作流工作室_演进方向.md)

---

## 一、定位红线与核心设计原则

V7 是本平台从 **「透明看多 Agent 怎么跑」** 升级为 **「可视化亲手搭多 Agent 怎么跑」** 的关键演进。无论功能如何扩展，以下 **5 条硬红线** 不可妥协：

1. **单机透明学习与调试工作台定位不变**：不做多租户 SaaS、不做企业 IAM/OIDC、不做微服务拆分，保持单体 Spring Boot 3.5 + Java 21 + React 19/TypeScript + H2/PG 双库轻量运行形态。
2. **声明 ≠ 授权（平台硬控制绝不让渡）**：用户自定义的私有 Agent、自定义工具、自定义工作流蓝图，**只能收窄、绝不能突破**平台五重硬约束交集：
   $$\text{生效权限} = \text{任务工作区授权} \cap \text{节点文件规格} \cap \text{角色权限上限} \cap \text{MCP 逐工具准入} \cap \text{ToolGateway 6.5 道安检门}$$
3. **唯一主力执行引擎（严禁新增双轨）**：工作流蓝图启动后，必须物化为标准 `WorkflowPlan` + `PlanNodeSpec` + `PlanNodeAgentBinding` + `PlanRevisionEdge` + `graphSha256`，交由唯一主力引擎 `WorkflowScheduler` 执行；严禁另起平行执行器。
4. **零 RCE 与全通道敏感数据治理**：严禁在宿主机 JVM 内直接 `eval` 用户脚本；所有出站 HTTP 必须经 `OutboundHttpClients` + `OutboundUrlGuard`（禁自建 `HttpClient`）；所有凭据以 `SecretCipher`（AES-256-GCM）密文落库；所有落库轨迹与载荷强制经 `JsonLeafMasker` + `SensitiveDataMasker` 脱敏。
5. **工程质量与迁移纪律**：严禁修改历史 Flyway 迁移（H2 `V1~V18`、PG `V1~V8` 永久冻结）；主代码严禁使用 `@Lob` 与旧时间 API（`Date`/`Calendar`/`Timestamp`）；前端严禁使用 `dangerouslySetInnerHTML`，中英 i18n 严格 1:1，严格遵守 `ArchitectureGuardTest` 全部 7 条 ArchUnit 架构规则。

---

## 二、当前现状与差距分析（基于 `master @ 433d458` 真实代码盘点）

### 2.1 现有可复用底座（约 70% 核心机制已验证落地）

| 层级 / 能力域 | 现有真实类与数据表 | 已具备的成熟能力 |
|---|---|---|
| **私有组件管理** | `dev.workbench.privateagent.*`（`PrivateComponentController` `/api/my/**`、`PrivateAgentService`、`PrivateAgentDraftService`、`PrivateSkillService`、`PrivateToolConfigService`、`PrivateAgentCatalog`）；表 `private_skills` / `private_skill_versions`、`private_tools` / `private_tool_versions`、`private_agents` / `private_agent_versions` | 已支持「一句话 → AI 草稿推荐已发布 Skill/Tool → 审核发布不可变版本（SHA-256）→ 归档」生命周期；以 `AgentDefinitionRef("pa-" + id, version)` 接入 `AgentDefinitionCatalog`；Skill 正文通过 `<untrusted_skill_playbook>` 隔离 |
| **MCP 与外部工具准入** | `UserMcpServerEntity` / `UserMcpToolEntity`（`V10__mcp_server_registry.sql`）、`McpToolAdmission`、`McpAgentTool`、`ToolFunnelProjector` | 已实现 STDIO/HTTP 受控连接、凭据加密存储、`REVIEWER` 全禁 / `ANALYST` 禁高风险的逐工具准入决策（`McpToolDecision`）与玻璃盒漏斗展示 |
| **图校验与计划物化** | `PlanDraftValidationController`（`POST /api/plans/validate-draft`）、`PlanDraftConflictAnalyzer`、`PlanCandidateValidator`、`PlanInitializationWriter`、`PlanExecutionGuard`、`PlanGraphFingerprint`（v6 摘要协议） | 已支持环路检测、并行写集互斥冲突定位（`byNodeKey`）、写节点强制独立只读审查约束、有界反思回边校验、节点规格与 Agent 绑定持久化（`plan_node_agent_bindings`） |
| **运行态调度与安全网关** | `WorkflowScheduler`、`RunLockRegistry`（64 槽分段锁）、`WorkflowNodeClaimer`、`WorkflowNodeSettler`、`WorkflowStoppedRunSettler`、`ToolGateway`（6.5 门 + Gate 5.5 HITL）、`JsonLeafMasker` | 已实现统一单轨并行 DAG 调度、断点暂停与拒绝回滚/取消协调、反思回边重置、全通道 JSON 叶子脱敏与树内限长 |
| **前端画布与契约基座** | `AgentsPage.jsx`、`AgentDraftDialog.jsx`、`PlanComposerCanvas.jsx`（`@xyflow/react` + `@dagrejs/dagre`）、`RunFlowGraph.jsx`、`NodeInspector.jsx`、`tsconfig.json`、`src/types/workbench.ts` | 已具备 React Flow 节点渲染、写集冲突红框高亮、右侧轻抽屉 + 宽屏玻璃盒弹窗、TypeScript 严格类型检查门禁 |

### 2.2 精确差距清单（V7 需要补齐的 6 大缺口）

| 编号 | 当前真实代码约束（精确位置） | 缺口与用户体验痛点 |
|---|---|---|
| **GAP-1** | `PrivateAgentService.java:40` 写死 `AGENT_ROLES = Set.of("ANALYST", "REVIEWER")` | 无法创建私有 **开发（`CODER`）** Agent；用户想构建“代码实现子 Agent”时被硬拒 |
| **GAP-2** | `private_agents` / `private_agent_versions` 仅有 `skill_refs_json`、`tool_refs_json`、`model_mode`、`model_strategy` | 私有 Agent **不能勾选**内置工具集合、外部 MCP 工具白名单及默认节点预算（`maxModelCalls`/`maxToolCalls`），也缺乏多轮对话式 Prompt 精炼、版本 Diff 与配方文件预览/导出 |
| **GAP-3** | `PrivateToolConfigService.java:29-30` 写死 `TOOL_EXECUTORS = Set.of("READ", "SEARCH")`；`PrivateAgentCatalog.java:88-92` 仅映射只读工具 | 用户无法配置受控单文件写原语（L1 `WRITE`）或受控外部 HTTP 钩子工具（L2 `HTTP`）；且配置阶段看不到该 Agent 在目标角色下的**预期工具权限漏斗** |
| **GAP-4** | `PlanComposerCanvas.jsx` 仅附着于单次任务的候选计划弹窗（`PlanCandidateDialog`） | 编排结果用完即丢，**不能保存为可复用、可版本化的多 Agent 工作流蓝图**；缺少「左资产库拖拽 + 中画布连线 + 右节点/连线双态检查器」的独立工作室体验 |
| **GAP-5** | `WorkflowPlan` / `PlanNode` 仅保存节点列表与依赖边，缺少连线级交接契约声明 | 设计态点击连线无法配置「预期交接产物、交接前人工断点开关、上下游权限收窄对照」 |
| **GAP-6** | `RunFlowGraph.jsx` 中边仅作静态连线展示，交接证据分散在下游节点的玻璃盒 Tab 里 | 运行态**点击画布连线**无法直达该条交接边的「上游产出 → 平台校验与权限收窄 → 下游实际注入 Prompt 的 `HANDOFF` 段落」三列真相 |

---

## 三、建设目标、范围边界与关键架构拍板

### 3.1 四大核心建设目标（To-Be）

1. **AI 引导的私有 Agent Prompt 工坊（文件化资产）**：
   - 用户通过自然语言或结构化引导描述角色目标、职责与禁止事项 → 后台 AI 梳理出合格的 System Prompt、输出契约与推荐 Skill/工具草稿 → 人工审阅修改、对比版本 Diff 并确认发布，沉淀为带 SHA-256 指纹的不可变版本，并支持以标准 **Markdown / JSON 配方文件** 视图预览与导出。
2. **可视化能力装配与受控工具扩展（L1 + L2）**：
   - 开放私有 Agent 的受控 `CODER` 角色（保持「声明 ≠ 授权」）；支持一站式勾选挂载 **Markdown Skill**、**内置受控工具**、**L1 声明式工作区工具（含受控 `WRITE`）**、**L2 受控 HTTP 工具**与**已授权 MCP 工具**，并配置默认节点预算；保存前提供实时的**预期工具权限漏斗预览**。
3. **三栏拖拽式多 Agent 工作流工作室（可复用蓝图）**：
   - 新增独立工作室路由 `/studio`：左栏拖拽私有 Agent / 内置角色 / Skill / 工具，中栏连线建立**实线数据交接边**与**虚线反思回边**并实时标红冲突，右栏提供**节点 / 连线双态检查器**；支持蓝图草稿保存、版本发布、一键按工作区启动并物化为标准 `WorkflowPlan` 交由 `WorkflowScheduler` 执行。
4. **交接处全链路玻璃盒透视（设计态 ↔ 运行态统一）**：
   - 运行态画布连线可点击且随执行进度动态点亮；点击任意一条交接边，弹出**「交接全链路透视抽屉」**，同屏对照上游交付证据、平台闸门（权限收窄 + 交接校验 + 断点记录）与下游实际注入上下文。

### 3.2 明确的非目标（Non-Goals）

- **绝不支持宿主机任意脚本执行（无 JVM `eval` / 无任意 shell 工具）**。
- **L3 Docker 沙箱自定义脚本工具暂不纳入 V7 首期**：待 L1 + L2 跑稳后再独立评估立项。
- **暂不做嵌套子工作流（Sub-Workflow 递归折叠）**：首期采用清晰的平铺 DAG（可包含协调/分析节点 + 并行子 Agent + 汇聚审查节点 + 有界反思回边），保证初学者一眼看懂且与现有 `PlanGraphFingerprint` / `WorkflowScheduler` 100% 兼容。
- **不新增第二套执行引擎**，不触碰历史 Flyway 迁移，不做多租户 SaaS 化改造。

### 3.3 立项前 3 项关键架构决策拍板

| 决策项 | 拍板结论 | 决策理由 |
|---|---|---|
| **1. 蓝图路径与工作区的绑定方式** | **相对路径模式（Glob/相对路径）+ 启动时按目标工作区动态解析并冻结** | 蓝图需要跨不同本地工作区复用，不能写死绝对路径；启动任务时由服务端用任务授权范围解析为具体文件清单（或目录白名单交集），越权或无匹配时直接拒绝，落库后仍保持不可变 `PlanNodeSpec` 摘要 |
| **2. 自定义工具首期安全范围** | **L1 声明式工作区工具（`READ`/`SEARCH`/`WRITE`）+ L2 受控 HTTP 工具**（复用现有 MCP 作为外部生态入口） | L1 零 RCE 风险且补齐了受控代码生成能力；L2 复用已验证的 `OutboundHttpClients`、`OutboundUrlGuard`、`SecretCipher` 与 Gate 5.5 审批，安全边界清晰可控 |
| **3. 主 Agent 与子 Agent 的组织模型** | **平铺 DAG + 节点语义标签（`COORDINATOR` / `WORKER` / `REVIEWER` 展示归类，底层权限仍收敛到 `AgentRole` 三枚举）** | 既满足用户“主 Agent 协调 + 多个子 Agent 分工 + 审查把关”的心智模型，又不需要打破 `AgentRole(ANALYST/CODER/REVIEWER)` 已被全仓 944 个测试锁死的权限矩阵 |

---

## 四、总体架构与包依赖设计（严格满足 7 条 ArchUnit 守卫）

### 4.1 全链路架构总图

```mermaid
flowchart TB
    subgraph FE["前端展示与编排层 (React 19 + TypeScript 契约)"]
        AG["/agents 私有 Agent 工坊\nAI Prompt 引导 · 版本 Diff · 配方预览 · 预期权限漏斗"]
        ST["/studio 拖拽式工作流工作室\n左: 资产抽屉 | 中: React Flow 画布 | 右: 节点/连线检查器"]
        RD["/runs/:id 运行态玻璃盒\nDAG 动态点亮 · 点击连线弹出三列交接透视抽屉"]
    end

    subgraph API["REST API 边界 (Controller 层，严禁直持 JPA)"]
        PC["PrivateComponentController\n/api/my/agents/** · /api/my/tools/**"]
        SC["WorkflowStudioController (新增)\n/api/studio/blueprints/**"]
        DC["ExecutionViewController (扩展)\n/api/runs/{id}/execution-view/handoff-edges/{from}/{to}"]
    end

    subgraph BIZ["业务编排与领域服务层"]
        PA["dev.workbench.privateagent\nAgent/Skill/Tool 版本管理 · Prompt 工坊 · 预期漏斗预览"]
        STU["dev.workbench.studio (新增顶层包 · 入度=0)\nBlueprintService · BlueprintValidator · BlueprintLaunchService"]
        PL["dev.workbench.planning\nPlanDraftConflictAnalyzer · PlanService · PlanExecutionGuard"]
        OR["dev.workbench.orchestration\nRunService · RunLockRegistry · WorkflowScheduler"]
        DL["dev.workbench.delivery\nExecutionNodeDetailProjector · HandoffEdgeProjector (新增)"]
    end

    subgraph CORE["受控内核与基础设施 (纯契约 / 安全隔离)"]
        FW["dev.workbench.framework\nToolGateway(6.5门) · OutboundHttpClients · SecretCipher · JsonLeafMasker"]
        INF["dev.workbench.infrastructure\nAgentScopeExecutor · GatewayAgentTool · HttpPrivateToolAdapter · McpToolAdmission"]
        DB["dev.workbench.persistence\nH2 V19 / PG V9 增量迁移 · 零 @Lob"]
    end

    AG --> PC
    ST --> SC
    RD --> DC

    PC --> PA
    SC --> STU
    DC --> DL

    STU --> PA
    STU --> PL
    STU --> OR
    OR --> PL
    OR --> INF
    PA --> FW
    PA --> INF
    INF --> FW
    PA --> DB
    STU --> DB
    PL --> DB
    DL --> DB
```

### 4.2 顶层包依赖无环证明（对应 `ArchitectureGuardTest` 7 条守卫）

根据当前代码库实测依赖：
- `dev.workbench.privateagent` 仅依赖 `{domain, framework, infrastructure, persistence}`，不依赖 `planning`、`orchestration`、`delivery`、`studio`。
- 新增顶层包 **`dev.workbench.studio`** 的**入度严格为 0**（没有任何已有包反向依赖 `dev.workbench.studio`）；其单向出边仅指向 `{domain, framework, infrastructure, ownership, persistence, privateagent, planning, workspace, orchestration}`。
- 由此数学保证：
  1. `topLevelPackagesMustBeFreeOfCycles`：**零环**。
  2. `domainMustStayPure` / `frameworkMustNotDependOnBusinessOrPersistence`：L2 HTTP 工具执行器放在 `infrastructure` 层，纯契约放在 `framework`，零反向污染。
  3. `agentScopeSdkMustStayInInfrastructure`：`io.agentscope` 封装仍严格隔离在 `infrastructure`。
  4. `controllersMustNotDependOnJpa`：`WorkflowStudioController` 仅依赖 `studio` 服务层。
  5. `mainCodeMustNotUseLob`：所有新增实体与字段零 `@Lob`。
  6. `httpClientCreationOnlyInsideOutboundAdapters`：L2 受控 HTTP 工具只调用 `OutboundHttpClients`（位于 `dev.workbench.framework.outbound`），绝不直接调用 `HttpClient.newHttpClient()` / `newBuilder()`。

---

## 五、核心领域模型与双库增量迁移设计（H2 `V19` / PG `V9`）

> 严守迁移红线：历史 `V1~V18`（H2）与 `V1~V8`（PG）**一字不动**；所有新列均给向后兼容默认值；H2 大文本列用 `CLOB`，PG 大文本列用 `TEXT`，JPA 实体严禁 `@Lob`。

### 5.1 既有私有资产表向后兼容扩展

| 目标表 | 新增列（H2 / PG 类型一致，除 CLOB/TEXT 外） | 默认值与兼容说明 |
|---|---|---|
| `private_agents` & `private_agent_versions` | `builtin_tools_json VARCHAR(1000) NOT NULL DEFAULT '[]'` | 显式勾选的内置受控工具 `ToolKind` 清单（如 `["WORKSPACE_READ","WORKSPACE_WRITE"]`）；旧版本默认 `[]` 时沿用既有推导逻辑 |
| `private_agents` & `private_agent_versions` | `mcp_tool_refs_json VARCHAR(4000) NOT NULL DEFAULT '[]'` | 勾选的外部 MCP 工具白名单引用（`serverId + exposedName`）；运行期仍必须过 `McpToolAdmission` 角色准入 |
| `private_agents` & `private_agent_versions` | `default_budget_json VARCHAR(500)` | 可选默认节点预算 JSON（`{"maxModelCalls":8,"maxToolCalls":12}`），可空；蓝图节点可显式覆盖 |
| `private_agents` & `private_agent_versions` | `prompt_sections_json CLOB / TEXT` | 可选结构化 Prompt 分段元数据（`roleSummary`/`duties`/`boundaries`/`handoffStyle`），供 Prompt 工坊与配方文件预览使用 |
| `private_tools` & `private_tool_versions` | `risk_level VARCHAR(16) NOT NULL DEFAULT 'LOW'` | 工具声明风险等级：`LOW` / `MEDIUM` / `HIGH`（`WRITE` 与写/外发 `HTTP` 服务端强制至少 `HIGH`，不允许前端伪造降级） |
| `private_tools` & `private_tool_versions` | `config_json CLOB / TEXT` | 扩展声明配置：L1 `WRITE` 的 `allowedPathPatterns`、`maxBytes`；L2 `HTTP` 的 `method`、`urlTemplate`、`headersMeta`、`bodySchemaJson`、`timeoutMs` |
| `private_tools` & `private_tool_versions` | `encrypted_secret_json CLOB / TEXT` | L2 `HTTP` 工具专用加密凭据（经 `SecretCipher` AES-256-GCM 加密的 Header/Bearer 密文，**绝不进入对外响应或版本导出文件**） |

> **不可变摘要升级**：旧版本保持 `private-agent-v1` 校验口径不变；发布含新字段的新版本采用 `private-agent-v2` 摘要协议，覆盖 `builtin_tools_json`、`mcp_tool_refs_json`、`default_budget_json` 与 `permission_role`，确保历史运行回放 100% 兼容。

### 5.2 新增工作流蓝图核心表（5 张表）

```mermaid
erDiagram
    workflow_blueprints ||--o{ workflow_blueprint_versions : "publishes immutable"
    workflow_blueprint_versions ||--o{ workflow_blueprint_nodes : "contains"
    workflow_blueprint_versions ||--o{ workflow_blueprint_edges : "connects"
    workflow_blueprint_versions ||--o{ workflow_blueprint_revision_edges : "reflects"

    workflow_blueprints {
        varchar id PK
        varchar owner_scope_key "服务端归属"
        varchar name "蓝图名称"
        varchar description "用途说明"
        varchar status "DRAFT | PUBLISHED | ARCHIVED"
        int current_version "最新发布版本号"
        clob draft_graph_json "草稿态画布图JSON"
        varchar draft_sha256 "草稿乐观锁摘要"
        varchar created_at
        varchar updated_at
        varchar archived_at
    }

    workflow_blueprint_versions {
        varchar blueprint_id PK
        int version PK
        varchar name
        varchar description
        varchar required_scope "TEXT_ONLY | WORKSPACE_READ_ONLY | WORKSPACE_WRITE_AUTHORIZED"
        int max_attempts
        varchar graph_sha256 "不可变图摘要 workflow-blueprint-v1"
        clob snapshot_json "完整冻结快照含画布坐标"
        varchar created_at
    }

    workflow_blueprint_nodes {
        varchar id PK
        varchar blueprint_id FK
        int version FK
        int sequence
        varchar node_key "图内唯一键"
        varchar label
        varchar semantic_role "COORDINATOR | WORKER | REVIEWER"
        varchar agent_kind "BUILTIN | PRIVATE"
        varchar definition_id "内置ID或pa-xxx"
        int definition_version
        varchar read_patterns_json "相对路径/Glob模式"
        varchar write_patterns_json "相对路径/Glob模式"
        varchar outputs_json "期望产出契约"
        varchar budget_json "单节点覆盖预算"
        varchar model_override_json "可选模型覆盖"
        boolean breakpoint_before "默认前置断点"
        double pos_x
        double pos_y
    }

    workflow_blueprint_edges {
        varchar id PK
        varchar blueprint_id FK
        int version FK
        varchar from_node_key
        varchar to_node_key
        varchar handoff_contract_json "交接契约: 必交产物/摘要要求"
        boolean breakpoint_on_handoff "交接前是否挂断点"
    }

    workflow_blueprint_revision_edges {
        varchar id PK
        varchar blueprint_id FK
        int version FK
        varchar reviewer_node_key
        varchar target_node_key
        int max_revisions "1..HARD_MAX_REVISIONS"
    }
```

**关键索引设计**：
- `idx_workflow_blueprints_owner_updated (owner_scope_key, updated_at)`：按归属拉取我的蓝图列表。
- `uk_blueprint_nodes_ver_key (blueprint_id, version, node_key)`：确保同一版本内节点键唯一。
- `uk_blueprint_edges_ver_pair (blueprint_id, version, from_node_key, to_node_key)`：防止重复交接边。
- `uk_blueprint_rev_ver_reviewer (blueprint_id, version, reviewer_node_key)`：与现有 `PlanExecutionGuard.validateRevisionEdges` 一致，同一审查节点最多一条反思回边。

---

## 六、五大核心子系统详细设计

### 6.1 AI 辅助 Prompt 工坊与私有 Agent 配方升级（`dev.workbench.privateagent`）

1. **放开受控 `CODER` 角色（补齐 GAP-1）**：
   - `PrivateAgentService.AGENT_ROLES` 扩展为 `Set.of("ANALYST", "CODER", "REVIEWER")`。
   - 校验不变量：
     - `REVIEWER` 角色严禁勾选 `WORKSPACE_WRITE`、L1 `WRITE`、L2 `HTTP` 或任何 MCP 工具（与 `McpToolAdmission.REVIEWER_FORBIDDEN` 及独立审查原则完全一致）；
     - `ANALYST` 角色严禁勾选 `WORKSPACE_WRITE`、L1 `WRITE` 或高风险 `HTTP`/MCP 工具；
     - `CODER` 角色允许声明写工具，但执行时仍必须由任务级写授权、节点 `writeFiles` 白名单、独立只读审查节点与 Gate 5.5 审批共同放行。
2. **结构化 Prompt 梳理与多轮打磨（补齐 GAP-2）**：
   - 在现有 `POST /api/my/agents/draft` 基础上增强：支持传入已有草稿 + 修订意见（`refinementFeedback`）进行迭代打磨，输出固定结构化字段：`name`、`description`、`permissionRole`、`promptSections`（`rolePosition` / `coreDuties` / `hardBoundaries` / `handoffFormat`）、合成后的 `responsibility`、`outputRequirements`、推荐 `skillRefs` / `builtinTools` / `toolRefs` / `mcpToolRefs` / `defaultBudget`。
   - 用户审阅编辑后点「发布」生成不可变版本 `vN`（冻结所有引用组件的版本号与 SHA-256）。
3. **配方文件视图与版本 Diff**：
   - 新增只读接口 `GET /api/my/agents/{id}/versions/{v}/recipe?format=md|json`，生成可读的声明配方文档（含角色、System Prompt、隔离 Skill 摘要、工具声明、预算、SHA-256，**严格剥离任何密钥**），供初学者直接阅读、下载或做两版本并排 Diff。
4. **预期工具权限漏斗预览**：
   - 新增 `POST /api/my/agents/preview-funnel`：给定角色 + 拟勾选的内置/私有/MCP 工具清单 + 假定工作区范围（只读 / 可写），直接复用平台 `AgentAssemblyPlanner` 与 `McpToolAdmission` 规则，返回「将被授予的工具」与「将被平台剥离的工具及 `reasonCode`」，让用户在设计期就亲眼看到平台硬控制逻辑。

### 6.2 自定义工具三级安全模型（首期落地 L1 + L2，预留 L3）

| 安全等级 | 定位 | 执行机制与强约束 |
|---|---|---|
| **L1 · 声明式工作区工具（默认推荐）** | `READ` / `SEARCH` / 受控 `WRITE` | 复用现有 `PrivateToolConfigService`，扩展 `TOOL_EXECUTORS = Set.of("READ", "SEARCH", "WRITE")`；声明 `fileExtensions` + `allowedPathPatterns` + `maxBytes`；运行时仍由 `GatewayAgentTool` 绑定至真实 `ToolKind.WORKSPACE_READ / SEARCH / WRITE`，**目标路径必须落入「工具路径模式 ∩ 节点文件规格 ∩ 任务授权白名单」三重交集**；`WRITE` 强制走乐观锁 `expectedSha256` 与 Gate 5.5 高危判定 |
| **L2 · 受控 HTTP 工具** | `HTTP`（仅允许 `GET` / `POST` / `PUT`） | 新增 `TOOL_EXECUTORS` 值 `"HTTP"`；配置 `urlTemplate`（仅允许路径/查询参数占位，禁止用户覆盖协议与主机名）、`headersMeta`、`bodySchemaJson`、`timeoutMs`（上限 30s）；凭据 Header 通过 `SecretCipher` 单独加密存于 `encrypted_secret_json`。运行时新增 `HttpPrivateToolAdapter`（位于 `dev.workbench.infrastructure`）：① 调用 `OutboundHttpClients` 创建/复用客户端（满足 ArchUnit 规则 7）；② 强制经 `OutboundUrlGuard` 校验目标 URL + 禁止 HTTP 重定向；③ `POST`/`PUT` 与带外部写入语义的调用固定定级 `HIGH` 触发 Gate 5.5 人工审批；④ 入参与响应强制经 `JsonLeafMasker` 脱敏与限长 |
| **L3 · 容器沙箱脚本（预留）** | 远期可选 | V7 首期不做；接口层仅通过 `executorKind` 枚举保留扩展位，服务端显式拒绝未实现类型 |

### 6.3 三栏拖拽式 Studio 画布与工作流蓝图引擎（`dev.workbench.studio`）

1. **三栏画布交互模型**：
   - **左栏（资产抽屉）**：分 Tab 展示「我的已发布 Agent（按主协调/分析/开发/审查分组）」「内置角色模板」「已发布 Skill」「内置/私有/MCP 工具」；支持拖拽 Agent 到画布生成节点，或拖拽 Skill/工具到节点卡片上触发快捷挂载提示。
   - **中栏（`@xyflow/react` 编排画布）**：
     - 节点卡片紧凑展示：语义角色色标、私有/内置 Agent 名称与 `vN`、读写权限徽章（只读 / 写授权 / 含高危审批）、单节点预算（`M:8 / T:12`）、断点红点标识；
     - 连线区分：**实线箭头 = 数据交接边**，**虚线回环箭头 = 审查反思回边（带 `≤N 次` 徽标）**；
     - 每次画布编辑经 350ms 防抖调用 `POST /api/studio/blueprints/validate`（复用于 `PlanDraftConflictAnalyzer` + 蓝图业务规则），实时把环路、并行写集重叠、写节点缺独立只读审查、角色越权挂载等错误通过 `byNodeKey` 标红到具体节点与连线。
   - **右栏（双态属性检查器）**：
     - **节点态**：编辑节点标签、语义角色、绑定 Agent 版本（支持一键跳转配方预览）、读/写路径模式、期望产出清单、单节点预算覆盖、模型覆盖、前置断点开关，并内嵌实时「预期工具权限漏斗」卡片；
     - **连线态（交接边）**：编辑交接契约（必交产物说明、交接摘要提示）、开启「交接前人工断点」、并实时并排展示**「上游授予权限 → 下游授予权限」收窄对照**（例如 `CODER[可写 + HTTP] → REVIEWER[纯只读 + 0 外部工具]`）。
2. **蓝图发布与运行物化（零双轨保证）**：
   - **发布（`POST /api/studio/blueprints/{id}/publish`）**：
     - 事务内二次运行服务端完整图校验（含所有引用私有 Agent 的归属与 `PUBLISHED` 状态核验，已归档或他人私有 Agent 一律拒绝发布）；
     - 冻结所有节点与边至 `workflow_blueprint_versions` + 3 张子表，计算不可变 `graph_sha256`（`workflow-blueprint-v1`）。
   - **一键启动（`POST /api/studio/blueprints/{id}/versions/{v}/launch`）**：
     - 接收 `{ goal, workspaceId, directoryScopes, fileScopes, excludedPaths, writeEnabled, modelMode, modelConnectionId, constraints, acceptanceCriteria }`；
     - `BlueprintLaunchService` 在单事务内执行：
       1. 核验蓝图版本归属与 `graph_sha256` 完整性；
       2. 核验每个节点引用的私有 Agent 版本仍归属当前用户（或内置定义）；
       3. 若蓝图含写节点，强制要求任务开启 `writeEnabled == true` 且目标工作区授权合法；
       4. 将节点声明的 `read_patterns` / `write_patterns` 在当前任务授权文件集内解析为具体 `readFiles` / `writeFiles`（越出授权范围或匹配为空的写模式直接阻断报错）；
       5. 构造标准 `CandidateRunPlan`（自动带上节点绑定 `AgentBinding`、`PlanNodeSpec`、单节点预算与 `RevisionEdge`），调用既有 `PlanInitializationWriter.initializeFromCandidate(...)` 写入 `workflow_plans` / `plan_nodes` / `plan_node_specs` / `plan_node_agent_bindings` / `plan_revision_edges`，并把蓝图中声明的 `breakpoint_before` / `breakpoint_on_handoff` 同步写入 `workflow_plan_controls`；
       6. 通过 `RunService` 提交后派发（`dispatchAfterCommit`），**100% 走 `WorkflowScheduler` 执行**，天然享有 64 槽分段锁、检查点恢复、What-If 分叉、多轮迭代与全套监控诊断！

### 6.4 交接处全链路玻璃盒透视（`dev.workbench.delivery` + `RunFlowGraph`）

1. **后端只读投影器 `HandoffEdgeProjector`**：
   - 新增接口 `GET /api/runs/{runId}/execution-view/handoff-edges/{fromNodeId}/{toNodeId}`（经 `OwnershipService` 归属校验）；
   - 零伪造数据，全部由已持久化权威表聚合：
     - **列 1 · 上游交付真相**：来自 `workflow_attempts`（最新/对应 `senderAttemptId` 的产出正文与终态）、`workflow_handoff_tool_evidence`、`workflow_handoff_write_evidence`（改动文件与 SHA-256）；
     - **列 2 · 平台闸门与权限收窄**：来自 `workflow_handoffs`、`workflow_handoff_checks`（4 项交接校验 `PASS/SKIP/DENY`）、`agent_assemblies`（上下游节点的 `ToolFunnelView` 并排对比，直观标出「下游相比上游被剥离了哪些工具」）、`events`（该交接点是否触发过断点挂起与人工放行记录）；
     - **列 3 · 下游实际接收真相**：来自下游节点对应 `receiverAttemptId` 的首条 `model_call_payloads` 中的 `dependencies` 交接段摘录，以及该次模型调用 `context_breakdown_json` 中的 `HANDOFF` 分段 Token 数与占比。
2. **前端运行态画布联动**：
   - `RunFlowGraph.jsx` 中每条边具备独立可点击热区与状态色（待流转灰 / 已交接绿 / 断点暂停琥珀 / 反思驳回虚线橙 / 拦截红）；
   - 点击任意交接边即滑出宽屏**「交接全链路透视抽屉（`HandoffEdgeDrawer.tsx`）」**，初学者一键就能看懂“上游出了什么 → 平台卡了什么 → 下游收了什么”。

### 6.5 前端信息架构与 TypeScript 契约规范

- **导航与路由**：
  - 侧边栏保留「工作台」「观察运行」「我的 Agent」「工作区与交付」「评测与监控」，新增一级入口 **「工作流工作室」（`/studio`）**；
  - `/agents` 升级为三标签工坊：「我的 Agent（含 AI Prompt 工坊、版本 Diff、配方文件预览、预期漏斗）」「我的 Skill」「我的工具（L1 工作区 + L2 受控 HTTP）」。
- **代码与类型规范**：
  - 所有 V7 新增接口与前端状态模型一律使用 **TypeScript（`.ts` / `.tsx`）**：新增 `src/types/studio.ts`、`src/api/studio.ts`、`src/features/studio/**`；
  - 严守函数组件、展示与业务逻辑分离（状态抽离至自定义 Hook `useStudioBlueprint` / `useHandoffEdge`）、严禁 `dangerouslySetInnerHTML`、长列表虚拟滚动、路由懒加载；
  - 中英词条 `zh-CN.json` / `en-US.json` 严格 1:1 同步，并在 CI 中自动门禁校验。

---

## 七、REST API 契约总表

所有接口均要求本地已登录会话（Cookie Session + CSRF Token，写请求强制携带），并在服务层通过 `OwnershipService` / `ExecutionScopeResolver` 校验当前用户的 `owner_scope_key`。

| 域 | 方法与路径 | 用途 | 关键校验与返回 |
|---|---|---|---|
| **Agent 工坊** | `POST /api/my/agents/draft`（扩展） | AI 生成或迭代打磨结构化 Prompt 草稿 | 支持 `idea` + 可选 `currentDraft` + `refinementFeedback`；返回结构化 `PromptSections` 与推荐能力清单 |
| **Agent 工坊** | `POST /api/my/agents/preview-funnel` | 设计期实时预览工具权限漏斗 | 返回 `ToolFunnelView`（授予列表 + 裁剪列表 + 逐工具 `McpToolDecision`） |
| **Agent 工坊** | `GET /api/my/agents/{id}/versions/{v}/recipe` | 导出可读 Agent 配方文件（`md` / `json`） | 仅返回不可变版本声明与 SHA-256，零密钥 |
| **工具扩展** | `POST/PUT /api/my/tools`（扩展） | 创建/更新 L1 `READ/SEARCH/WRITE` 与 L2 `HTTP` 工具 | `HTTP` URL 经 `OutboundUrlGuard` 校验；密钥字段经 `SecretCipher` 加密，响应仅返掩码 |
| **工作流蓝图** | `GET /api/studio/blueprints` | 列出当前用户的蓝图（含最新版本号与状态） | 按 `owner_scope_key` 过滤 |
| **工作流蓝图** | `POST /api/studio/blueprints` | 新建蓝图草稿 | 返回 `BlueprintView`（含 `draftSha256`） |
| **工作流蓝图** | `PUT /api/studio/blueprints/{id}` | 保存蓝图画布草稿 | 强制校验 `expectedDraftSha256` 乐观锁，冲突返回 `409` |
| **工作流蓝图** | `POST /api/studio/blueprints/validate` | 画布实时校验（只读不落库） | 返回 `{ valid, errors, conflicts, conflictingNodeKeys, byNodeKey, edgeWarnings }` |
| **工作流蓝图** | `POST /api/studio/blueprints/{id}/publish` | 发布不可变蓝图版本 `vN` | 事务内全图复核 + 写版本与子表 + 计算 `graphSha256` |
| **工作流蓝图** | `POST /api/studio/blueprints/{id}/archive` | 归档蓝图（不影响历史已运行实例） | 仅修改状态，不删版本快照 |
| **工作流蓝图** | `GET /api/studio/blueprints/{id}/versions` | 查询历史发布版本列表 | 归属校验 |
| **蓝图启动** | `POST /api/studio/blueprints/{id}/versions/{v}/launch` | 按目标工作区物化为标准 `WorkflowPlan` 并启动运行 | 返回 `{ taskId, runId, planVersionId }`；提交后派发至 `WorkflowScheduler` |
| **交接透视** | `GET /api/runs/{id}/execution-view/handoff-edges/{from}/{to}` | 查询运行态某条交接边的三列全链路真相 | 返回 `HandoffEdgeDetail`（上游交付 + 平台校验与权限对比 + 下游接收与 `HANDOFF` Token） |

---

## 八、安全、并发、事务与数据一致性设计

1. **归属与防越权（零信任输入）**：
   - 蓝图引用的每一个私有 Agent、Skill、工具、MCP 工具、以及启动时的目标工作区与 BYOK 模型连接，均在**保存、发布、启动三个阶段**按当前 `owner_scope_key` 全量复核；跨用户引用统一抛出 `EmptyResultDataAccessException`（HTTP 404），防止探测他人资源存在性。
2. **L2 受控 HTTP 工具专项安全防线**：
   - URL 模板仅允许替换路径段/查询参数，且参数必须 URL 编码，禁止拼接协议、主机或 `@` 凭据段；
   - 每次执行前对渲染后的最终 URL 重新执行 `OutboundUrlGuard.validate(...)`（防 DNS Rebinding / 私网 / 云元数据 SSRF）；
   - `HttpClient` 配置 `Redirect.NEVER` 禁止跟随重定向绕过校验；
   - 响应体严格限制最大字节数（例如 256 KB）后再经 `JsonLeafMasker` 脱敏，杜绝 OOM 与密钥泄露。
3. **并发与事务边界**：
   - 蓝图草稿更新通过 `expectedDraftSha256` 乐观锁防并发覆盖；
   - 蓝图发布在单个 `@Transactional` 中完成版本表与节点/边/反思回边表的原子写入；
   - 蓝图启动在单个事务中创建 `Task` + `Run` + 物化 `WorkflowPlan` + `WorkflowPlanControl`（预设断点），事务提交后再经 `RunDispatchService.dispatchAfterCommit(runId)` 派发，并受 `RunLockRegistry` 64 槽分段锁保护。
4. **冷数据与脱敏口径统一**：
   - 蓝图启动生成的运行记录复用既有 `model_call_payloads` / `tool_call_traces` / `context_artifacts` / `agentscope_sessions` 表，天然受 `DataRetentionService` 定时冷清理保护（活跃运行豁免，审计主干永不删除），且所有模型与工具轨迹自动经 `JsonLeafMasker` 叶子级脱敏与结构保真限长。

---

## 九、分阶段迭代交付计划与验收门禁

严格遵循小步稳健交付，将 V7 拆为 **3 个可独立验收、独立提交的迭代包**：

| 迭代包 | 变更范围与数据库迁移 | 必配自动化测试与验收门禁 |
|---|---|---|
| **V7-1：私有 Agent 工坊升级与 L1/L2 工具** | H2 `V19` + PG `V9`（仅扩展 `private_agents*`/`private_tools*`）；开放 `CODER`；AI Prompt 迭代打磨、配方文件导出、预期权限漏斗预览；L1 `WRITE` 与 L2 `HTTP` 工具实现；升级 `/agents` UI | ① 单元测试：`CODER` 私有 Agent 仍被写白名单与 Gate 5.5 拦截；`REVIEWER` 禁止挂载写/HTTP/MCP；L2 HTTP 阻断 SSRF 与重定向且凭据零回显；`private-agent-v1` 历史版本向下兼容；② `ArchitectureGuardTest` 7/7（验证 L2 HTTP 未绕过 `OutboundHttpClients`）；③ 前后端全量门禁 + 中英 1:1 校验 |
| **V7-2：拖拽式 Studio 画布与工作流蓝图** | H2 `V20` + PG `V10`（新增 5 张 `workflow_blueprint*` 表）；新增 `dev.workbench.studio` 包；蓝图 CRUD/乐观锁/图校验/不可变发布/一键物化启动 `WorkflowScheduler`；新增 `/studio` 三栏拖拽工作室（`.ts`/`.tsx` 强类型） | ① 后端集成测试：蓝图成环/写集重叠/写节点无独立审查/跨用户引用全部阻断；发布后一键启动完整走通 `WorkflowScheduler` + 反思回边 + 断点 + Gate 5.5；② 前端测试：拖拽创建节点、连线建立交接与反思回边、写集冲突标红、保存/发布/启动闭环；③ `ArchitectureGuardTest` 7/7（验证 `studio` 入度 0 零环） |
| **V7-3：交接处全链路玻璃盒透视** | 新增 `HandoffEdgeProjector` 与 `/handoff-edges/{from}/{to}` 只读端点；`RunFlowGraph.jsx` 边可点击与动态状态色；新增 `HandoffEdgeDrawer.tsx` 三列真相抽屉 | ① 后端集成测试：端到端验证三列证据（上游产出与工具回执 + 平台校验与权限收窄对比 + 下游 `HANDOFF` 上下文占比）100% 源自真实落库记录、零伪造；② 前端组件测试：点击画布交接边打开三列抽屉、缺数据降级提示准确；③ 洁净 LF 副本全量前后端门禁 + 独立第三方评审签收 |

---

## 十、兼容性与风险控制清单

| 风险点 | 影响 | 缓解与回滚策略 |
|---|---|---|
| 旧 `private-agent-v1` 历史版本字段为空 | 历史运行回放或旧私有 Agent 解析失败 | 新增列全部设置向后兼容默认值；`PrivateAgentCatalog` 按版本字段是否非空平滑回退旧推导逻辑，并增加历史版本反序列化回归测试 |
| 私有 `CODER` 开放后用户误配越权 | 写工具扩散至未授权文件或绕过审查 | 保留硬约束：任何含写节点的蓝图必须存在直接依赖它的独立只读 `REVIEWER` 节点（复用 `PlanExecutionGuard.requireIndependentReview`），且写入始终走任务工作区白名单 + Gate 5.5 |
| L2 HTTP 工具引入 SSRF 或超时拖垮执行线程 | 探测内网服务或阻塞工作线程池 | 强制 `OutboundHttpClients` + `OutboundUrlGuard` + 禁重定向 + 单次超时硬上限（≤30s）+ 响应体大小上限（≤256 KB） |
| 蓝图路径模式在目标工作区匹配出过多文件 | 节点写集爆炸或上下文溢出 | 复用 `WorkspaceService` 路径解析并设置单节点文件数上限，启动前返回精确解析预览；上下文仍受 `MultiTierContextCompactor` 四级压缩兜底 |
| 双库（H2 / PostgreSQL）DDL 漂移 | PG 环境升级失败 | 每次迭代同步提供 H2 与 PG 双份增量脚本，零 `@Lob`、`LegacySchemaUpgradeIntegrationTest` 必跑通过 |
