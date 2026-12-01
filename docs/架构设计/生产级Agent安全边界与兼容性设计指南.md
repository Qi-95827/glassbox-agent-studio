# 生产级 Agent 安全边界与兼容性设计指南

> **文档定位**：结合 Glass-Box Agent Studio（基线 `master @ ed15d58`，H2 `V1~V21` / PostgreSQL `V1~V11`）真实源码与多轮独立安全审查实战，系统拆解 **「生产级多 Agent 系统的 6 道核心安全边界如何落到代码」**，以及 **「加上严苛安全边界后，如何平滑兼容历史版本、老数据、单机模式与降级运行」**。  
> **阅读对象**：负责将 AI Agent 从 Demo 推向生产落地的工程师、架构师与安全审计人员。

---

## 一、总览：为什么“安全边界 + 向后兼容”是生产 Agent 的核心分水岭

在 Demo 阶段，让大模型连上工具、改个文件、发个 HTTP 请求只需要几十行代码；一旦进入真实环境，系统会立刻撞上两股相互撕扯的力量：

1. **安全收缩力（Zero-Trust / Fail-Closed）**：模型输出、上游 Agent 交付、外部 MCP 描述、客户端表单字段全部是**不可信输入**；任何“预览说拦截、运行却放行”“审批通过后凭据悄悄换了”“事务回滚了后台还在跑”的缝隙，都会直接演变成越权写入、SSRF、凭据泄露或不可审计的幽灵副作用。
2. **演进兼容力（Zero-Breakage Upgrade）**：系统不是一张白纸——库里已有 `v1` 历史私有 Agent、旧工具版本、未带摘要的历史审批单、`v1–v8` 工作流计划、缺少上下文归因行的历史运行，以及未初始化账号的单机 `LOCAL` 使用方式。如果粗暴加新约束，轻则老数据无法恢复分叉，重则升级直接失败。

本项目的总设计原则只有一句话：**「新契约默认收紧（Fail-Closed），老协议显式识别、受控降级，绝不靠“猜空值”或“放宽新边界”去迁就历史。」**

```mermaid
flowchart LR
    U["用户/模型不可信输入"] --> G1["边界 1: 同源能力契约\nEffectiveToolGrant + 四重交集"]
    G1 --> G2["边界 2: 审批与凭据生命周期\n双摘要复核 + 读写锁包事务"]
    G2 --> G3["边界 3: 出站网络硬固定\n单次解析 + 套接字核验 + HTTPS"]
    G3 --> G4["边界 4: 事务原子与防篡改\n提交后派发 + v9 现场重算"]
    G4 --> G5["边界 5: 玻璃盒脱敏与对象隔离\n先脱敏后截断 + 统一 404 + 清理凭证"]
    G5 --> G6["边界 6: 架构红线静态守卫\nArchUnit 9/9 + 双库逐段迁移"]
```

---

## 二、边界 1：能力授权边界（声明 ≠ 授权）与 V1/V2 协议兼容

### 2.1 安全边界怎么实现

1. **五处消费同一份不可变服务端契约**：
   - 核心载体：`dev.workbench.framework.tool.EffectiveToolGrant`（含 `exposedName`、`kind`、`sourceKind`、`sourceId`、`sourceVersion`、`specSha256`、`effect`、`minimumRiskLevel`、`allowedPaths`、`allowedExtensions`）。
   - 解析入口：`PrivateToolGrants.resolve(role, specs, readPaths, writePaths)` 是预览接口、装配快照、工具注册与 Gate 5.5 共用的**唯一裁定入口**；`beforeTool` 只按装配记录复核工具类型/版本并通过 `authorization.requireCurrent(taskId)` 校验当前任务授权，不重复解析授予。
2. **角色硬矩阵（服务端二次强制，忽略前端伪造降级）**：
   - `REVIEWER`：禁止一切写入与 L2 HTTP；独立审查节点还必须同时满足 `workspaceRead == false`（`PlanExecutionGuard`）。
   - `ANALYST`：禁止写入、禁止 `HIGH` 风险及全部写方法 HTTP（仅允许 `LOW` 只读 `GET`）。
   - `CODER`：允许受控写与 `GET/POST/PUT`，但 L1 `WRITE` 与 L2 写语义 HTTP 服务端强制 `minimumRiskLevel = HIGH`，最终风险永远取 `max(策略风险, grant.minimumRiskLevel())`。
3. **L1 写工具四重交集 + 改参复核**：
   - 私有 `WRITE` 严禁读取 `authorizedPaths`（读集），只能从 `context.writePaths()` 出发，依次与「任务工作区授权 ∩ 允许扩展名 ∩ `allowedPathPatterns` Glob」求交（`PrivateToolGrants.java:64-73`）。
   - 人工在 Gate 5.5 审批抽屉使用 `APPROVE_WITH_EDITED_ARGS` 改参后，`editedValidate` 必须重跑完整四重交集与参数校验，防止人工误改或恶意诱导越出写白名单。
4. **MCP 实时绑定与漂移强制升危**：
   - `McpToolProvider` 优先按稳定 `serverId + toolName` 绑定（而非可变 `serverSlug`），预览接口（`PrivateAgentStudioService`）与运行期共用 `bindingsForOwner()` 实时解析。
   - 工具禁用/删除立即裁为 `MCP_TOOL_UNAVAILABLE`；服务端重探测发生风险升危或 `schemaDrifted()` 时，强制按 `HIGH` 处理并按 `serverId|toolName|schemaSha256` 计算实时摘要，进入 Gate 5.5 高风险审批判断（找不到满足含实时规格摘要在内复用条件的历史决定时新建审批单；若同一份已漂移规格已获批，后续同参同摘要调用仍可命中该历史决定）；若工具缺失 schema、显式返回 JSON `null`、非对象或含尾随 token，则 `schemaSha256()` 与 `specSha256()` 均显式返回空串，由审批层拒绝复用任何历史批准（模型注册层与摘要层共用同一严格解析器）。

### 2.2 在该边界下如何兼容历史版本

| 历史场景 | 潜在冲突 | 兼容设计（不牺牲新边界） |
|---|---|---|
| **V1 vs V2 私有 Agent 空列表歧义** | V1 未保存内置/MCP 勾选列，旧行默认值为 `'[]'`；V2 用户明确取消全部工具也是 `'[]'`。若只靠 `'[]'` 判断，要么破坏 V1，要么把 V2 空集放宽成全量授权 | 新增显式协议列 `spec_protocol`（默认 `'private-agent-v1'`）：**`v1` 走历史推导（`null`/旧语义兼容）；`v2` 显式 `'[]'` 严格授予 0 个内置/MCP 工具** |
| **历史 L1 私有工具未配置 `allowedPathPatterns`** | 新版要求文件写工具支持 Glob 路径模式收窄，但历史已发布工具 `allowedPathPatterns` 为空 | `PrivateToolGrants.filterPatterns()` 在 `patterns` 为空时原样返回已过「写集 ∩ 扩展名」交集的文件列表，**不误伤历史工具，同时绝不扩大写集** |
| **仅挂私有 `WRITE`、内置 `[]` 的 V2 `CODER`** | 旧计划物化校验只从内置列表读取 `definition.tools()`，会导致纯私有写 `CODER` 被误拒 | 统一让声明、物化与装配消费同一解析结果，把合法私有写工具映射入节点定义能力，既放通合法 V2 组合，又不放松非 `CODER` 禁写约束 |

---

## 三、边界 2：出站网络与凭据零泄露边界（防 SSRF / DNS 重绑定 / 响应回显）

### 3.1 安全边界怎么实现

出站链路严格遵循**「顺序即安全边界」**，由 `ToolHttpRequestGuard` → `HttpPrivateToolAdapter` → `PinnedOutboundHttpClient` → `BoundedHttpBodyReader` 四段接力，并受 `ArchitectureGuardTest` 规则 7 静态兜底：

1. **冻结配置与单次 DNS 预校验（`ToolHttpRequestGuard`）**：
   - `origin`（无 userinfo/query/fragment）、`method`、`pathTemplate`、`allowedQueryKeys`、`timeoutMs (≤30s)`、`maxResponseBytes (≤256KB)` 全部由已发布工具版本冻结；模型只能传 `pathParams` / `query` / `body`。
   - 手工按段拼接 URI，避免 `URI` 多参构造器二次编码 `%`，并拦截路径段中的 `/`、`..`、`%2F`。
   - **单调时钟总时限从 DNS 解析之前起算**；通过固定有界线程池（2 线程 / 16 队列 / `AbortPolicy`）在剩余预算内调用**唯一一次** `HostResolver`，校验全部 A/AAAA 记录并**强制禁回环与内网/元数据/保留段**，产出不可变 `ValidatedTarget(uri, host, pinnedAddresses)`。超时立即取消 `Future`，迟到结果无权发送。
2. **套接字层 IP 固定与最后一层网络拦截器（`PinnedOutboundHttpClient`）**：
   - 直接复用编译类路径已有的 `okhttp3.OkHttpClient`（5.3.2），构造基础客户端强制 `Proxy.NO_PROXY`、`followRedirects(false)`、`followSslRedirects(false)`，不重试任何请求。
   - 单次请求绑定自定义 `PinnedDns`（仅对冻结 `host` 返回 `pinnedAddresses`，绝不二次解析），同时请求 URL 保留原域名以维持 HTTP `Host`、TLS SNI 与 X.509 证书域名校验。
   - **拒绝点设在最后一个 OkHttp 网络拦截器**（而非禁止抛异常/重入的 `EventListener`）：在每次真实网络交换（无论新建连接还是连接池复用连接）核对 `verifyOrigin()` 与 `target.matches(chain.connection().socket().getInetAddress())`；任一不符立即抛 `SendFailure`（0 HTTP 请求发出、绝不解密凭据）；`EventListener` 仅记录观测事件。
3. **凭据零泄露五道防线**：
   - **双处强制 HTTPS**：`PrivateToolSpec` 发布校验 + `HttpPrivateToolAdapter.requireHttpsForCredentials()` 发送前二次拦截，携密请求对明文 `http://` 必发 0 请求。
   - **校验通过后才注密**：`credentials.get()` 只在网络拦截器核验 origin 与对端 IP 全部通过后才执行，明文仅存于本次内存请求对象。
   - **危险头剥离**：`PrivateToolSecretService.parseHeaders()` 自动丢弃 `Host`、`Content-Length`、`Connection`。
   - **服务端生成掩码**：`PrivateToolSecretService.mask()` 彻底忽略客户端传入的摘要字符串，只根据真实凭据的 Header 键名生成不可逆掩码（如 `Authorization 已配置 ****`）。
   - **响应体回显擦除 + 256 KB 硬截断**：`BoundedHttpBodyReader` 按 `min(maxResponseBytes, 256 KB)` 流式读取并在超限时立刻关流丢弃；`HttpPrivateToolAdapter.redactCredentials()` 在结果进入模型上下文、审计与轨迹前，对本次注入凭据的完整值、空白分词片段（≥8 字符）及其 Base64 与 URL 编码变体全部替换为 `***`。

### 3.2 在该边界下如何兼容历史与单机本地模型

| 历史/本地场景 | 潜在冲突 | 兼容设计 |
|---|---|---|
| **本地 Ollama / vLLM 需要访问 `127.0.0.1`** | 全局 `OutboundUrlGuard` 为本地模型提供了 `workbench.outbound.allow-loopback` 开关，若 L2 HTTP 工具共用该开关会导致工具直打宿主机内网服务 | **策略硬隔离**：BYOK/Embedding/MCP 保留 `OutboundUrlGuard` 的 `allow-loopback` 配置；`ToolHttpRequestGuard.checkAddresses()` **永久无条件拒绝回环与私网地址，不存在放行开关** |
| **早于 HTTPS 校验落库的历史工具数据** | 仅在发布入口拦截携密 `http://` 无法拦住升级前已落库的历史数据 | 在 `HttpPrivateToolAdapter.execute()` 保留**发送前二次 HTTPS 拦截**（`requireHttpsForCredentials`），历史脏配置在执行期依然 0 请求阻断 |
| **测试夹具需要连接受控本地 HTTPS 服务** | ArchUnit 规则 7 禁止 `framework.outbound` 之外创建 `HttpClient`/`OkHttpClient` 或调用 `newBuilder()` | 在 `dev.workbench.framework.outbound` 包内提供受控测试入口注入自签证书 `SSLContext`，生产构造器严格保持默认系统信任库，既不弱化生产校验也不破坏 ArchUnit 守卫 |

---

## 四、边界 3：Gate 5.5 审批完整性与凭据轮换并发边界

### 4.1 安全边界怎么实现

1. **双摘要审批绑定（`ToolApprovalService`）**：
   - `tool_approval_requests` 新增 `tool_spec_sha256`（请求落库时写入 `EffectiveToolGrant.specSha256`）与 `final_args_sha256`（仅在 `APPROVE` / `APPROVE_WITH_EDITED_ARGS` 的同一次 `decideIfPendingWithDigest` 条件更新中按 `CanonicalJson` 键排序、数组保序、拒重复键计算写入；`REJECT` / `EXPIRED` 严格保持 `NULL`）。
   - 审批复用（`latestReusable`）必须同时匹配 `(runId, nodeId, toolName, toolVersion, originalArgsJson, toolSpecSha256)`，并对取回的实际生效参数（普通批准取原参、改参批准取编辑参）现场重算 `finalArgsSha256` 校验一致，防审批篡改与规格漂移重放。
2. **凭据撤销与单机读写锁覆盖事务提交（`PrivateToolSecretService` + `HttpPrivateToolAdapter`）**：
   - `private_tool_secret_versions` 维护不可复用递增版本号与 `revoked_at` 撤销时间戳。
   - 单机进程按 `toolId` 分配 `ReentrantReadWriteLock`：
     - **轮换持写锁覆盖事务提交**：写锁在 `TransactionTemplate` **外层**获取，事务内原子完成「撤销旧有效凭据 + 写入新凭据 + 发布引用新凭据与新 `specSha256` 的工具版本」，直到提交或回滚彻底完成后才在 `finally` 释放写锁（避免 `@Transactional` 代理在释放锁之后才提交的经典竞态）。
     - **发送持限时读锁**：`HttpPrivateToolAdapter` 用 `readLock.tryLock(waitNanos, NANOSECONDS)` 把等锁耗时计入单调总截止时间；持锁期间校验 `requireLive()`；凭据解密进一步延后到网络拦截器完成 `verifyOrigin()` 与真实对端核验之后（由 `Supplier` 懒加载并缓存），**网络调用全程不持有数据库事务**。因此：先拿到读锁的在途请求保留原结果；轮换提交后恢复的旧运行立即命中 `CREDENTIAL_VERSION_REVOKED` 且 0 请求发出；轮换事务回滚则旧授权不受影响。

### 4.2 在该边界下如何兼容历史审批单

| 历史场景 | 潜在冲突 | 兼容设计 |
|---|---|---|
| **升级前 `V8` 遗留的历史审批单两列摘要均为 `NULL`** | 如果一刀切要求所有审批行 `tool_spec_sha256` 与 `final_args_sha256` 非空，升级前后进行中的 V1 内置工具运行将无法复用已有批准 | **双向严格判别（`ToolApprovalService.specMatches` & `finalArgsMatches`）**：仅当「当前请求为 V1 内置工具（无规格摘要）且历史库行也无规格摘要」时才允许继续复用；**MCP 与私有工具即使两侧都为空摘要也一律拒绝复用**，任一侧携带摘要而另一侧为空或不等同样拒绝并重建审批 |
| **历史调用方仍传 `maskedSummary` 参数** | 直接改签名会破坏旧接口与测试调用 | 保留方法签名参数 `ignoredClientSummary`，服务端内部忽略并强制由真实凭据生成掩码，实现零破坏安全升级 |

---

## 五、边界 4：事务提交后派发、并发幂等与计划防篡改边界

### 5.1 安全边界怎么实现

1. **事务边界与提交后派发（`BlueprintLaunchService` + `RunService`）**：
   - 蓝图启动由 `TransactionTemplate` 将「子表读取 + 摘要核验 + 物化落库 + 幂等行插入 + 注册提交后派发回调（`dispatcher.dispatchAfterCommit`）」全部收进**同一事务**。外层事务任意异常回滚时，运行数 = 0、幂等行 = 0、派发次数 = 0。
   - **并发幂等键竞态恢复**：同一 `(owner_scope_key, client_request_id)` 并发写入命中唯一索引 `DataIntegrityViolationException` 时，冲突方事务回滚后独立查回胜者记录：比对 `request_sha256`——同参返回胜者 `runId`（`replayed=true`，0 二次派发），异参返回 `409 Conflict`。
2. **规范化子表权威 + 现场重算防篡改（`BlueprintLaunchService` + `PlanGraphFingerprint v9` + `PlanExecutionGuard`）**：
   - 蓝图启动不信任缓存的 `snapshot_json`，而是从规范化子表（`workflow_blueprint_nodes`/`_edges`/`_revision_edges`）重建图并重算 `BlueprintGraph.digest()`，与 `versionRow.graphSha256()` 不符直接 `409` 拒启。
   - `PlanGraphFingerprint v9` 在 `v8` 摘要之上追加绑定「来源蓝图 + 节点模型覆盖 + **从 `contract_json` 正文现场重算的边契约摘要**」（不盲信库内可能被改写的 `contract_sha256`），执行前由 `PlanExecutionGuard` 重算比对，篡改即拒执行。
3. **启动期冻结与授权集内安全 Glob 展开**：
   - 启动期按 `node.modelOverride > privateAgent.FIXED > launchRequest.model` 冻结最终节点模型，按字段合并 `node.budgetJson` 覆盖 `privateAgent.defaultBudgetJson`，同步复核 BYOK 归属（不存在/外属统一 `404`、本人禁用 `422`）、宿主密钥资格与 `BudgetPricing` 冻结，执行器只消费冻结结果不再反向覆写。
   - 路径展开严格限制在**目标工作区当前已授权文件集内**使用 `PathMatcher("glob:...")`，禁止绝对路径与 `..`，写模式匹配为空直接 `422`，展开后立即检查节点间写集两两互斥（冲突即拒，0 运行、0 派发）。

### 5.2 在该边界下如何兼容历史计划与分叉

| 历史场景 | 潜在冲突 | 兼容设计 |
|---|---|---|
| **历史 `v1–v8` 运行计划与模板计划摘要** | 如果所有计划都强切 `v9` 算法，已落库的旧运行在恢复、继续或检查点校验时会全部因图摘要不匹配而失败 | **按需升级协议**：`PlanGraphFingerprint.fingerprint()` 仅在存在边契约时才生成 `workflow-graph-v9`；无契约的模板/候选/历史计划继续落回 `v1–v8`，**摘要逐字节不变** |
| **旧桩 / 无源计划版本的 What-If 分叉** | `RunForkService` 升级为构造 `CandidateRunPlan v2`（保留 `scopeType`、`maxAttempts`、预算、覆盖、契约、来源），但历史无扩展元数据的旧计划没有 v2 字段 | `CandidateRunPlan` 严格校验 `v1` 不得夹带 `v2` 字段；`RunForkService` 对有源版本的运行保真构造 `v2`，对历史无源计划版本的旧桩平滑退回 `v1`，保证老运行分叉不中断 |
| **既有库表 `max_attempts` 与 `scope_type` 约束** | `workflow_plans` 基线约束 `max_attempts BETWEEN 1 AND 2` 与 `workflow_plan_scope_v3`（`TEXT_ONLY` 要求 `authorization_sha256 IS NULL`） | 蓝图版本表直接对齐 `CHECK(max_attempts BETWEEN 1 AND 2)` 与 `scope_type` 约束（反思循环另走独立 `max_revisions ∈ [1, 3]`），零破坏兼容历史双库基线 |

---

## 六、边界 5：玻璃盒脱敏、对象归属隔离与诚实降级边界

### 6.1 安全边界怎么实现

1. **对象归属先验 + 统一 404 防存在性枚举**：
   - 交接边接口（`HandoffEdgeProjector`）在读取任何边数据前先执行 `ownership.requireRun(runId)`，再校验 `plan_node_dependencies` 中确存在有向边 `from → to`；跨用户、不存在、非依赖对、反边、错边轮次统一返回 **404**，响应体不泄露任何摘录。
   - 蓝图、工作区与 BYOK 连接遵循同一口径：非本人或不存在统一 **404**，防止攻击者通过 `404` vs `422` 探测他人资源 ID。
2. **长期审计元数据先脱敏再截断（`HandoffAttributionStore`）**：
   - 认领落库 `workflow_handoff_context_attributions.excerpt_preview` 前，先对**完整上游正文**过 `JsonLeafMasker.maskAndTruncate()`（JSON 走叶子键名脱敏，纯文本自动回退 `SensitiveDataMasker` 凭据规则），再截取 ≤200 字符，避免长周期审计表留存明文凭据。
3. **归因诚实性与逐调用载荷清理凭证**：
   - 认领期同事务只预插 `ACCEPTED_NO_MODEL_CALL`（`model_call_id = NULL`）；首调归因前移至模型适配器交付前，按 `Msg` 消息边界与单行逐条隔离，再按 `dependencyNodeId` 定位到单条依赖交付区段，用后缀自动机公共子串区间并集计算保留字符（中段窗口同样计入、过滤 <24 字符碎片）；跨消息/跨行断开或依赖标记丢失时立即停止计数，在截断回退解码未闭合 JSON 字符串前缀时遇尾部转义序列（如孤立 `\`、不完整 `\u`）或原始/转义孤立 UTF-16 代理项亦立即停计，绝不跨消息/跨依赖借用，历史缺归因行诚实降级。
   - `DataRetentionService` 在同一清理事务内按 `model_call_id` 条件删除载荷，**仅当删除行数 == 1 时**写入 `model_call_payload_purges` 凭证（事务失败回滚、重复清理幂等）。
   - 查询期严格区分四态 `payloadAvailability`：`AVAILABLE`（有载荷行）、`PAYLOAD_PURGED`（无载荷且命中逐调用凭证）、`UNAVAILABLE`（已绑定调用但无载荷也无凭证，覆盖流式进行中/失败/取消/历史未知，绝不误报清理或可用）、`NOT_APPLICABLE`（尚未调用或系统检查接收端）。

### 6.2 在该边界下如何兼容历史运行、系统检查与单机模式

| 场景 | 潜在冲突 | 兼容设计 |
|---|---|---|
| **单机免登录 vs 多账号安全模式** | 本地初学者启动即用不愿配复杂账号；一旦初始化账号后又必须强登录 + CSRF + 归属隔离 | 继承 `AuthenticationFilter` 与 `SecurityConfiguration`：`!auth.initialized()` 时进入单机 `LOCAL` 归属（仍受 `LocalOriginFilter` 同源保护）；初始化后自动切换会话登录 + CSRF + `owner_scope_key` 严格隔离 |
| **V7-3 之前的历史运行（无归因行、无清理凭证）** | 旧运行没有 `workflow_handoff_context_attributions`，也无法区分旧载荷缺失是“从未落库”还是“早年清理” | **诚实降级、绝不伪造数据**：归因显式标 `LEGACY_ESTIMATE_ONLY`（提示仅可看整次 `HANDOFF` 估算，不向单边瞎分摊）；无凭证的缺载荷统一标 `UNAVAILABLE`（原因未知），绝不补造 `model_call_payload_purges` |
| **系统检查作为交接接收方（无 Agent 尝试）** | 系统检查不创建 `workflow_attempts`，也不调用模型 | API 升级为成对选择键 `?receiverKind=AGENT\|SYSTEM_CHECK&receiverId=...`；系统检查直接读取既有权威表 `workflow_check_inputs`（含冻结 `result_sha256`），接收侧漏斗/模型/Token 显式展示「不适用」，绝不虚构尝试或归因行 |
| **尚未认领的真实依赖边** | 节点还没跑到，交接表为空 | 稳定返回 `HTTP 200` + `occurrences: []` + `latest: null`（前端抽屉渲染清晰空态），绝不因空值抛 NPE |

---

## 七、边界 6：防止安全边界退化的工程守卫体系

安全边界最怕的不是“第一天没写对”，而是“三个月后某个新需求悄悄绕过去了”。本项目用 4 套自动化门禁把上述边界焊死在 CI 里：

1. **ArchUnit 架构测试（`ArchitectureGuardTest` 9/9）**：
   - 顶层业务包无环依赖；`domain` 与 `framework` 纯层隔离（禁止反向依赖业务/持久化/`studio`）；
   - `studio` 顶层包入度严格为 0（保证工作室可插拔，不侵入内核）；
   - 规则 7（含正反夹具）封死 `dev.workbench.framework.outbound..` 之外创建 `java.net.http.HttpClient`、`okhttp3.OkHttpClient`、`OkHttpClient.Builder` 以及调用 `OkHttpClient.newBuilder()`；
   - 主代码零 `@Lob`、Controller 零直接 JPA 依赖、AgentScope SDK 仅限基础设施层。
2. **双库逐段迁移守卫（`SchemaSegmentUpgradeTest` + `FlywayMigrationCompatibilityTest`）**：
   - 历史迁移 H2 `V1~V18`、PG `V1~V8` 永久冻结；
   - H2 `V18→V19→V20→V21` 与真实 PostgreSQL 16 + `pgvector` `V8→V9→V10→V11` 逐段验证历史数据保留、新表就绪与 `CHECK`/外键约束拒绝非法数据。
3. **跨区域与前端红线守卫**：
   - 后端每次门禁在中/英文区域（`-Duser.language=en -Duser.country=US`）双跑，保证 Ubuntu Linux CI 零 locale 漂移；
   - 前端零 `dangerouslySetInnerHTML`，中英 i18n 键严格 1:1（2,235 : 2,235）。
4. **活体安全与时序回归测试矩阵**：
   - 包括但不限于：`HttpPrivateToolHttpsEchoIntegrationTest`（自签 HTTPS 回显 0 明文 + 明文 0 请求）、`PrivateHttpRotateDuringApprovalIntegrationTest`（批准→暂停→轮换→恢复 0 请求）、`HttpPrivateToolAdapterLockTimeoutTest`（写锁阻塞按截止时间退出）、`PrivateWriteApprovalIntegrationTest`（私有 CODER 写入五场景）、`BlueprintLaunchTransactionIntegrationTest`（回滚 0 派发 + 并发幂等）、`PlanGraphFingerprintTamperTest`（篡改契约正文拦截）、`HandoffEdgeProjectorOwnershipTest`（跨用户与非依赖边统一 404）。

---

## 八、生产落地自查清单（给其他 Agent 项目的可复用模板）

如果你要把这套方法迁移到其他生产级 Agent 系统，上线前按这 10 条逐项打勾即可：

1. [ ] 预览页、装配层、工具注册、执行拦截与审批网关是否消费**同一份服务端能力契约**？
2. [ ] 新增权限收紧后，历史数据是否通过**显式协议版本号**（而非猜测空数组/空字符串）做兼容区分？
3. [ ] 文件写入是否严格取**节点写集**（绝不混用读集），且人工改参后是否重跑完整路径与模式交集？
4. [ ] 所有出站 HTTP 工具是否强制单次 DNS 校验 + 套接字对端核验 + 禁代理 + 禁重定向 + 流式响应字节硬上限 + 单调总截止时间？
5. [ ] 携密请求是否强制 HTTPS、凭据是否在对端核验后才注入、响应回显与异常堆栈是否擦除明文？
6. [ ] 审批单是否绑定工具规格摘要与生效参数摘要，并在凭据轮换时用**覆盖事务提交的锁**阻断旧引用偷跑？
7. [ ] 异步执行派发是否严格放在**事务提交之后**（`afterCommit`），幂等键是否经得住并发唯一约束竞态？
8. [ ] 计划/蓝图执行前是否从权威存储**现场重算摘要**而非盲信缓存 JSON 或摘要列？
9. [ ] 长期审计与可视化表写入前是否先全量脱敏，对象级 API 是否先校验归属并统一返回 404 防枚举？
10. [ ] 历史缺失字段与冷清理数据是否有**独立清理凭证**并采用「诚实降级」（绝不把未知猜成已清理或已注入）？
