/**
 * 生产级 Agent 安全边界全景主图（09）与三张专题深潜子图（09.1 / 09.2 / 09.3）元数据。
 * 每一处防线同时给出「加了什么防护」「真实 Java 实现类」「历史/单机兼容策略」。
 */
import type { SafetyArchitectureTopicMeta } from '../../types/architectureInternals';

export const SAFETY_MAIN_TOPICS: SafetyArchitectureTopicMeta[] = [
  {
    id: 'production-safety-boundaries',
    group: 'production-safety',
    badge: '09',
    title: {
      'zh-CN': '生产级 Agent 安全边界全景（6 道纵深防线）',
      'en-US': 'Production Agent Safety Boundaries (6 Defense Layers)'
    },
    shortTitle: {
      'zh-CN': '生产安全边界全景',
      'en-US': 'Safety Boundaries'
    },
    tagline: {
      'zh-CN':
        '新契约默认 Fail-Closed 收紧，老协议显式识别、受控降级：贯穿接入、授权、审批、出站、事务与审计 6 道防线，并由 ArchUnit 9 条红线防退化。',
      'en-US':
        'Fail-closed on new contracts with explicit, controlled legacy compatibility across 6 defense layers, guarded continuously by 9 ArchUnit checks.'
    },
    defaultNode: 'boundary-grant',
    principles: [
      {
        title: { 'zh-CN': '零信任输入与同源裁定', 'en-US': 'Zero-Trust & Single Source of Truth' },
        body: {
          'zh-CN':
            '模型输出、上游交接、客户端摘要和外部 MCP 描述均视作不可信输入；预览、装配、注册与审批全部消费同一服务端契约。',
          'en-US':
            'Model outputs, handoffs, client summaries, and MCP schemas are untrusted; preview, assembly, registration, and approvals share one server contract.'
        }
      },
      {
        title: {
          'zh-CN': '显式协议兼容、绝不靠猜空值',
          'en-US': 'Explicit Protocol Compatibility'
        },
        body: {
          'zh-CN':
            '通过 spec_protocol（v1/v2）、图摘要分级（v1–v8 vs v9）和逐调用清理凭证识别历史数据，老运行无损运行而绝不放宽新边界。',
          'en-US':
            'Uses explicit spec_protocol (v1/v2), tiered graph digests (v1–v8 vs v9), and per-call purge proofs so legacy runs stay intact without loosening new guards.'
        }
      },
      {
        title: { 'zh-CN': '机器守卫防退化', 'en-US': 'Automated Anti-Regression Guards' },
        body: {
          'zh-CN':
            'ArchUnit 9 条规则 + 双库逐段迁移（H2 V18→V21 / PG V8→V11）+ 活体安全测试把安全边界焊死在 CI 里。',
          'en-US':
            '9 ArchUnit guardrails, staged H2/PG migrations (V18→V21 / V8→V11), and live security tests lock boundaries into CI.'
        }
      }
    ],
    nodes: {
      'boundary-access': {
        label: {
          'zh-CN': '防线 1 · 接入、鉴权与对象隔离',
          'en-US': 'Layer 1 · Access & Ownership'
        },
        role: { 'zh-CN': '对象归属边界', 'en-US': 'Ownership Boundary' },
        tone: 'blue',
        intent: {
          'zh-CN':
            '在读取任何运行、交接边、蓝图、工作区或 BYOK 连接前，先校验会话/CSRF 与当前账号所有权；越权与不存在统一返回 404 防枚举。',
          'en-US':
            'Verifies session/CSRF and owner scope before reading any run, handoff edge, blueprint, workspace, or BYOK connection; unauthorized and missing IDs both return 404.'
        },
        codeRefs: [
          'SecurityConfiguration.java',
          'AuthenticationFilter.java',
          'LocalOriginFilter.java',
          'OwnershipService.java'
        ],
        drillTo: 'security-persistence',
        controls: [
          {
            'zh-CN':
              '交接边接口先执行 ownership.requireRun(runId)，再校验真实有向依赖边 from→to，杜绝跨用户读取。',
            'en-US':
              'Handoff edge endpoints call ownership.requireRun(runId) first and verify the directed dependency edge from→to.'
          },
          {
            'zh-CN':
              '外属或不存在的 BYOK 连接、蓝图与运行统一返回 404，防止通过 404/422 差异探测他人资源。',
            'en-US':
              'Foreign or missing BYOK connections, blueprints, and runs uniformly return 404 to prevent existence-oracle enumeration.'
          },
          {
            'zh-CN': '写请求强制 CSRF 校验，本地模式叠加 LocalOriginFilter 同源来源保护。',
            'en-US':
              'Mutating endpoints enforce CSRF tokens alongside LocalOriginFilter same-origin protection.'
          }
        ],
        classDetails: [
          {
            className: 'SecurityConfiguration',
            sourcePath: 'backend/src/main/java/dev/workbench/auth/SecurityConfiguration.java',
            summary: {
              'zh-CN': '配置会话认证、CSRF 策略与接口鉴权白名单。',
              'en-US': 'Configures session auth, CSRF rules, and endpoint security matchers.'
            }
          },
          {
            className: 'AuthenticationFilter',
            sourcePath: 'backend/src/main/java/dev/workbench/auth/AuthenticationFilter.java',
            summary: {
              'zh-CN': '未初始化账号时映射单机 LOCAL 模式，初始化后强制登录态。',
              'en-US':
                'Maps uninitialized local installs to LOCAL mode and enforces login once initialized.'
            }
          },
          {
            className: 'LocalOriginFilter',
            sourcePath: 'backend/src/main/java/dev/workbench/app/LocalOriginFilter.java',
            summary: {
              'zh-CN': '拦截跨站本地来源伪造请求，守住单机端口边界。',
              'en-US': 'Blocks cross-origin forged requests targeting the local studio port.'
            }
          },
          {
            className: 'OwnershipService',
            sourcePath: 'backend/src/main/java/dev/workbench/ownership/OwnershipService.java',
            summary: {
              'zh-CN': '统一校验运行、任务与资产归属当前 owner_scope_key。',
              'en-US': 'Enforces per-owner isolation across runs, tasks, and user assets.'
            }
          }
        ],
        compatibility: [
          {
            scenario: {
              'zh-CN': '单机初学者零配置启动（未初始化账号）',
              'en-US': 'Zero-config local startup (uninitialized auth)'
            },
            strategy: {
              'zh-CN':
                '!auth.initialized() 时自动归属 LOCAL 作用域并保留 LocalOriginFilter；初始化账号后无缝切换强会话 + CSRF + 多用户隔离。',
              'en-US':
                'Falls back to LOCAL scope protected by LocalOriginFilter when uninitialized, switching seamlessly to strict session + CSRF once accounts are initialized.'
            }
          }
        ]
      },
      'boundary-grant': {
        label: {
          'zh-CN': '防线 2 · 同源能力契约与四重交集',
          'en-US': 'Layer 2 · Unified Tool Grants'
        },
        role: { 'zh-CN': '最小权限收窄', 'en-US': 'Least-Privilege Narrowing' },
        tone: 'green',
        intent: {
          'zh-CN':
            '声明 ≠ 授权：预览、装配快照、工具注册与 Gate 5.5 共用 EffectiveToolGrant；beforeTool 只按装配记录复核工具类型/版本并校验当前任务授权，不替代授予解析。写工具严格取节点写集四重交集，MCP 实时绑定防漂移。',
          'en-US':
            'Declaration is never a grant: preview, assembly, registration, and Gate 5.5 share EffectiveToolGrant; beforeTool only rechecks assembled tool kind/version and current task authorization, not a second grant resolution. Writes enforce a 4-way path intersection and live MCP admission.'
        },
        codeRefs: [
          'EffectiveToolGrant.java',
          'PrivateToolGrants.java',
          'PrivateToolSpec.java',
          'McpToolProvider.java'
        ],
        drillTo: 'tool-gateway',
        controls: [
          {
            'zh-CN':
              '角色硬矩阵：REVIEWER 禁写且禁全部 L2 HTTP（独立审查须 workspaceRead=false）；ANALYST 禁写与高危 HTTP；CODER 写语义一律强制 HIGH。',
            'en-US':
              'Role matrix: REVIEWER has zero writes and zero L2 HTTP (independent review requires workspaceRead=false); ANALYST forbids writes and high-risk HTTP; CODER write ops are forced HIGH.'
          },
          {
            'zh-CN':
              '私有 WRITE 仅从 context.writePaths() 出发求「写集 ∩ 任务授权 ∩ 扩展名 ∩ allowedPathPatterns」四重交集，绝不读入只读集。',
            'en-US':
              'Private WRITE intersects writePaths() ∩ task auth ∩ allowedExtensions ∩ allowedPathPatterns only, never expanding into read-only paths.'
          },
          {
            'zh-CN':
              'MCP 优先按 serverId + toolName 实时绑定，预览接口与运行期共用 bindingsForOwner()，schemaDrifted() 强制按 HIGH 进 Gate 5.5。',
            'en-US':
              'MCP binds by serverId + toolName with shared live resolution across preview and runtime; schemaDrifted() forces HIGH approval.'
          }
        ],
        classDetails: [
          {
            className: 'EffectiveToolGrant',
            sourcePath:
              'backend/src/main/java/dev/workbench/framework/tool/EffectiveToolGrant.java',
            summary: {
              'zh-CN':
                '五处共用的不可变工具授予契约（来源、版本、specSha256、最低风险与收窄后路径）。',
              'en-US':
                'Immutable server grant shared across all 5 enforcement points with source, version, specSha256, min risk, and narrowed paths.'
            }
          },
          {
            className: 'PrivateToolGrants',
            sourcePath: 'backend/src/main/java/dev/workbench/framework/tool/PrivateToolGrants.java',
            summary: {
              'zh-CN': '唯一静态解析入口：角色准入、扩展名过滤与 Glob 四重交集只写一遍。',
              'en-US':
                'Single static resolver for role admission, extension filtering, and 4-way glob intersection.'
            }
          },
          {
            className: 'PrivateToolSpec',
            sourcePath: 'backend/src/main/java/dev/workbench/framework/tool/PrivateToolSpec.java',
            summary: {
              'zh-CN':
                '解析并校验 L1/L2 工具声明，强制写语义 HIGH 与携密 HTTPS，计算规范化 specSha256。',
              'en-US':
                'Parses and validates L1/L2 tool specs, enforces HIGH write risk and HTTPS for secrets, and computes canonical specSha256.'
            }
          },
          {
            className: 'McpToolProvider',
            sourcePath:
              'backend/src/main/java/dev/workbench/infrastructure/mcp/McpToolProvider.java',
            summary: {
              'zh-CN': '按白名单与 serverId 筛选 MCP 工具，检测禁用、升危与 schema 漂移。',
              'en-US':
                'Filters MCP tools by allowlist and serverId, detecting disabled, escalated, or schema-drifted tools.'
            }
          }
        ],
        compatibility: [
          {
            scenario: {
              'zh-CN': 'V1 历史私有 Agent（未显式勾选内置/MCP 列）',
              'en-US': 'Legacy v1 private agents (no explicit allowlists)'
            },
            strategy: {
              'zh-CN':
                '由 spec_protocol 列显式判别：v1 保留历史推导不破坏旧 Agent；v2 显式空数组 [] 严格授予 0 项。',
              'en-US':
                'Explicit spec_protocol separates legacy v1 derivation from v2 explicit empty allowlists ([] grants 0 tools).'
            }
          },
          {
            scenario: {
              'zh-CN': '历史 L1 私有工具未填 allowedPathPatterns',
              'en-US': 'Legacy L1 private tools without allowedPathPatterns'
            },
            strategy: {
              'zh-CN':
                'filterPatterns() 对空模式原样保留已通过「写集 ∩ 扩展名」的交集，既兼容旧工具又绝不扩大权限。',
              'en-US':
                'Empty patterns preserve the already-narrowed writePaths ∩ extensions intersection without expanding scope.'
            }
          }
        ]
      },
      'boundary-approval': {
        label: {
          'zh-CN': '防线 3 · Gate 5.5 双摘要审批与轮换锁',
          'en-US': 'Layer 3 · Gate 5.5 & Rotation Lock'
        },
        role: { 'zh-CN': '防重放与撤销隔离', 'en-US': 'Anti-Replay & Revocation' },
        tone: 'amber',
        intent: {
          'zh-CN':
            '审批单持久化 tool_spec_sha256 与 final_args_sha256 双摘要，改参必须二次复核；凭据轮换用按工具 ID 的读写锁包住事务提交，阻断旧密偷跑。',
          'en-US':
            'Persists tool_spec_sha256 and final_args_sha256 on approvals with edited-arg revalidation; secret rotation wraps transaction commit inside a per-tool write lock.'
        },
        codeRefs: [
          'ToolApprovalService.java',
          'ToolGateway.java',
          'PrivateToolSecretService.java',
          'SecretCipher.java'
        ],
        drillTo: 'safety-approval-rotation',
        controls: [
          {
            'zh-CN':
              '仅 APPROVE / APPROVE_WITH_EDITED_ARGS 在条件更新中写入规范化 final_args_sha256，REJECT/EXPIRED 保持 NULL。',
            'en-US':
              'Only approve decisions persist canonical final_args_sha256 inside decideIfPendingWithDigest; reject/expired remain NULL.'
          },
          {
            'zh-CN':
              '复用批准前现场重算生效参数摘要并强校验 tool_spec_sha256，规格或 MCP schema 漂移立刻重建审批。',
            'en-US':
              'Approval reuse recomputes effective args digest and strictly compares tool_spec_sha256, forcing re-approval on any drift.'
          },
          {
            'zh-CN':
              '轮换写锁包裹 TransactionTemplate 提交；发送读锁限时获取（tryLock），撤销后同一暂停运行恢复必返 CREDENTIAL_VERSION_REVOKED 且 0 请求。',
            'en-US':
              'Rotation write lock spans TransactionTemplate commit; senders acquire timed read locks and fail closed with CREDENTIAL_VERSION_REVOKED (0 requests) after rotation.'
          }
        ],
        classDetails: [
          {
            className: 'ToolApprovalService',
            sourcePath: 'backend/src/main/java/dev/workbench/tool/ToolApprovalService.java',
            summary: {
              'zh-CN': '管理审批单生命周期、双摘要条件更新与严格复用核验。',
              'en-US':
                'Manages approval lifecycle, atomic dual-digest updates, and strict reuse checks.'
            }
          },
          {
            className: 'PrivateToolSecretService',
            sourcePath:
              'backend/src/main/java/dev/workbench/privateagent/PrivateToolSecretService.java',
            summary: {
              'zh-CN':
                'AES-256 加密存储凭据版本、按工具 ID 读写锁包提交轮换、服务端生成掩码并剥离危险头。',
              'en-US':
                'Encrypts secret versions, wraps rotation commits in per-tool write locks, generates server-side masks, and strips unsafe headers.'
            }
          },
          {
            className: 'ToolGateway',
            sourcePath: 'backend/src/main/java/dev/workbench/framework/tool/ToolGateway.java',
            summary: {
              'zh-CN': '串联 6 道安检门与 Gate 5.5，改参放行强制重跑作用域校验。',
              'en-US':
                'Runs the 6 security gates plus Gate 5.5, re-checking scope on edited arguments.'
            }
          }
        ],
        compatibility: [
          {
            scenario: {
              'zh-CN': 'V8 升级前遗留的历史审批单（摘要列为 NULL）',
              'en-US': 'Pre-V19 legacy approval rows (NULL digests)'
            },
            strategy: {
              'zh-CN':
                '仅当请求和库行双侧均无规格摘要（V1 历史工具）时允许复用；所有 V2/MCP 请求遇空摘要一律重建审批。',
              'en-US':
                'Reuse is only permitted when both request and row lack spec digests (legacy V1); any V2/MCP request with missing digest triggers fresh approval.'
            }
          }
        ]
      },
      'boundary-outbound': {
        label: {
          'zh-CN': '防线 4 · 出站套接字固定与凭据零泄露',
          'en-US': 'Layer 4 · Pinned Outbound & Zero Leak'
        },
        role: { 'zh-CN': '防 SSRF / 重绑定 / 回显', 'en-US': 'Anti-SSRF & Secret Scrubbing' },
        tone: 'red',
        intent: {
          'zh-CN':
            '单调总时限从 DNS 解析前起算，有界池仅解析 1 次并禁回环；OkHttp 最后一层网络拦截器核验真实对端 IP 后才注密，携密强制 HTTPS，响应 256 KB 截断并擦除回显凭据。',
          'en-US':
            'Monotonic deadline starts before single bounded DNS check (no loopback); final OkHttp network interceptor verifies live socket peer IP before injecting secrets over HTTPS with 256 KB cap and echo scrubbing.'
        },
        codeRefs: [
          'ToolHttpRequestGuard.java',
          'PinnedOutboundHttpClient.java',
          'BoundedHttpBodyReader.java',
          'HttpPrivateToolAdapter.java'
        ],
        drillTo: 'safety-outbound-http',
        controls: [
          {
            'zh-CN':
              '单次 DNS + 自定义 PinnedDns + 网络拦截器核对 socket.inetAddress（新连接与池内复用连接全覆盖）+ Proxy.NO_PROXY + 禁双重定向。',
            'en-US':
              'Single DNS + custom PinnedDns + final network interceptor peer IP check (new & pooled connections) + Proxy.NO_PROXY + redirects disabled.'
          },
          {
            'zh-CN':
              '发布与发送双处强制携密请求使用 https://；响应正文流式限 256 KB 并擦除明文/Base64/URL 编码凭据变体。',
            'en-US':
              'Double-enforces HTTPS for credentialed calls, streams max 256 KB, and scrubs raw/Base64/URL-encoded credential echoes.'
          },
          {
            'zh-CN':
              'ArchUnit 规则 7 封堵 outbound 包外构造 HttpClient / OkHttpClient / newBuilder()。',
            'en-US':
              'ArchUnit rule 7 blocks creating HttpClient, OkHttpClient, or OkHttpClient.newBuilder() outside framework.outbound.'
          }
        ],
        classDetails: [
          {
            className: 'ToolHttpRequestGuard',
            sourcePath:
              'backend/src/main/java/dev/workbench/framework/outbound/ToolHttpRequestGuard.java',
            summary: {
              'zh-CN':
                '冻结 origin、逐段编码 URI、白名单 query、2 线程有界池单次解析并强制禁回环/私网。',
              'en-US':
                'Freezes origin, encodes path segments, allowlists query keys, and resolves DNS once in a bounded pool with loopback/private blocked.'
            }
          },
          {
            className: 'PinnedOutboundHttpClient',
            sourcePath:
              'backend/src/main/java/dev/workbench/framework/outbound/PinnedOutboundHttpClient.java',
            summary: {
              'zh-CN':
                'OkHttp 5.3.2 封装：自定义 Dns + 最后一层网络拦截器核验真实对端后再注入凭据。',
              'en-US':
                'OkHttp 5.3.2 wrapper pinning DNS and verifying real peer IP inside the final network interceptor before secret injection.'
            }
          },
          {
            className: 'BoundedHttpBodyReader',
            sourcePath:
              'backend/src/main/java/dev/workbench/framework/outbound/BoundedHttpBodyReader.java',
            summary: {
              'zh-CN': '按上限 + 1 字节流式探测超限并立刻中止关流，防止 OOM。',
              'en-US':
                'Streams up to limit + 1 bytes and aborts immediately on overflow to prevent OOM.'
            }
          },
          {
            className: 'HttpPrivateToolAdapter',
            sourcePath:
              'backend/src/main/java/dev/workbench/infrastructure/agentscope/HttpPrivateToolAdapter.java',
            summary: {
              'zh-CN': '串联单调总时限、限时读锁、二次 HTTPS 拦截、发送与响应凭据擦除。',
              'en-US':
                'Coordinates monotonic deadline, timed read lock, secondary HTTPS check, sending, and response credential redaction.'
            }
          }
        ],
        compatibility: [
          {
            scenario: {
              'zh-CN': '本地 Ollama / vLLM 模型服务需要访问 127.0.0.1',
              'en-US': 'Local Ollama / vLLM model endpoints on 127.0.0.1'
            },
            strategy: {
              'zh-CN':
                'BYOK/Embedding/MCP 保留 OutboundUrlGuard 的 allow-loopback 开关；L2 HTTP 工具独立走 ToolHttpRequestGuard 永久禁回环，互不串扰。',
              'en-US':
                'BYOK/Embedding/MCP keep OutboundUrlGuard allow-loopback while L2 HTTP tools permanently block loopback in ToolHttpRequestGuard.'
            }
          },
          {
            scenario: {
              'zh-CN': '早于 HTTPS 校验落库的历史工具配置',
              'en-US': 'Legacy tool rows persisted before HTTPS enforcement'
            },
            strategy: {
              'zh-CN':
                'HttpPrivateToolAdapter 发送前执行二次 requireHttpsForCredentials() 拦截，保证明文目标 0 请求。',
              'en-US':
                'Secondary requireHttpsForCredentials() guard blocks plaintext targets at send time with 0 requests.'
            }
          }
        ]
      },
      'boundary-tx-plan': {
        label: {
          'zh-CN': '防线 5 · 事务提交后派发与计划防篡改',
          'en-US': 'Layer 5 · After-Commit & Plan Integrity'
        },
        role: { 'zh-CN': '原子性与防篡改', 'en-US': 'Atomicity & Tamper Proof' },
        tone: 'purple',
        intent: {
          'zh-CN':
            '蓝图启动从规范化子表重算摘要、在授权集内安全展开 Glob、单事务落库并注册提交后派发；v9 现场重算契约正文防篡改，分叉完整保真。',
          'en-US':
            'Launches materialize from normalized child tables, expand globs strictly within authorized files, dispatch only after commit, and recompute v9 contract digests from payload JSON.'
        },
        codeRefs: [
          'BlueprintLaunchService.java',
          'RunService.java',
          'PlanGraphFingerprint.java',
          'PlanExecutionGuard.java'
        ],
        drillTo: 'safety-tx-attribution',
        controls: [
          {
            'zh-CN':
              'TransactionTemplate 包裹物化 + 幂等行 + dispatchAfterCommit；回滚时运行 0 行、派发 0 次；并发同键唯一冲突自动查回胜者（同参复用 / 异参 409）。',
            'en-US':
              'TransactionTemplate wraps materialization + idempotency + dispatchAfterCommit (rollback = 0 runs, 0 dispatches); concurrent key clashes recover winner or return 409.'
          },
          {
            'zh-CN':
              '启动只读规范化子表并核验 graph_sha256；v9 从 contract_json 现场重算摘要并绑定蓝图来源与节点模型覆盖。',
            'en-US':
              'Reads normalized blueprint child tables against graph_sha256; v9 recomputes contract_json digests live and binds blueprint source and node model overrides.'
          },
          {
            'zh-CN':
              '启动期冻结「节点覆盖 > 私有 FIXED > 任务模型」、合并默认预算、校验定价账本并在授权集内展开 Glob 后判写集互斥。',
            'en-US':
              'Freezes nodeOverride > private FIXED > launch model, merges default budgets, freezes pricing, and checks write disjointness after authorized glob expansion.'
          }
        ],
        classDetails: [
          {
            className: 'BlueprintLaunchService',
            sourcePath: 'backend/src/main/java/dev/workbench/studio/BlueprintLaunchService.java',
            summary: {
              'zh-CN': '蓝图单入口校验、子表物化、Glob 展开、模型/预算/定价冻结与并发幂等控制。',
              'en-US':
                'Single blueprint launch orchestration: normalized table validation, glob expansion, model/budget/pricing freeze, and idempotency.'
            }
          },
          {
            className: 'PlanGraphFingerprint',
            sourcePath: 'backend/src/main/java/dev/workbench/planning/PlanGraphFingerprint.java',
            summary: {
              'zh-CN':
                '计算工作流图不可篡改摘要（v1–v8 历史冻结，v9 现场重算契约正文并绑定来源/覆盖）。',
              'en-US':
                'Computes tamper-evident workflow graph digests (v1–v8 frozen, v9 recomputing contracts with source and model overrides).'
            }
          },
          {
            className: 'PlanExecutionGuard',
            sourcePath: 'backend/src/main/java/dev/workbench/planning/PlanExecutionGuard.java',
            summary: {
              'zh-CN': '节点执行前重算图摘要与独立审查约束（写节点须有直接下游无读权 REVIEWER）。',
              'en-US':
                'Re-verifies graph digests and independent no-read reviewer invariants before execution.'
            }
          },
          {
            className: 'RunForkService',
            sourcePath: 'backend/src/main/java/dev/workbench/planning/RunForkService.java',
            summary: {
              'zh-CN': 'What-If 分叉完整继承 v2 字段（scope/maxAttempts/预算/覆盖/契约/来源）。',
              'en-US': 'Preserves full CandidateRunPlan v2 metadata across What-If forks.'
            }
          }
        ],
        compatibility: [
          {
            scenario: {
              'zh-CN': '历史 v1–v8 运行计划、模板计划与旧桩分叉',
              'en-US': 'Historical v1–v8 plans, templates, and legacy stubs'
            },
            strategy: {
              'zh-CN':
                '无边契约计划自动落回 v1–v8（摘要逐字节不变）；旧桩分叉平滑退回 CandidateRunPlan v1；蓝图 max_attempts 直接对齐既有 1..2 约束。',
              'en-US':
                'Plans without edge contracts stay byte-identical on v1–v8; legacy fork stubs fall back to v1; max_attempts aligns with the existing 1..2 CHECK constraint.'
            }
          }
        ]
      },
      'boundary-audit': {
        label: {
          'zh-CN': '防线 6 · 脱敏审计、清理凭证与 ArchUnit',
          'en-US': 'Layer 6 · Redacted Audit & ArchUnit'
        },
        role: { 'zh-CN': '透明不泄密 · 防退化', 'en-US': 'Honest Glass-Box & CI Guard' },
        tone: 'green',
        intent: {
          'zh-CN':
            '长期审计摘录先全量脱敏再截断；载荷冷清理同事务写入逐调用凭证区分四态；ArchUnit 9 条自动化规则 + 双库逐段升级防止安全边界退化。',
          'en-US':
            'Masks full handoff excerpts before truncating, writes per-call purge proofs atomically for honest 4-state availability, and locks architecture with 9 ArchUnit tests.'
        },
        codeRefs: [
          'JsonLeafMasker.java',
          'HandoffAttributionStore.java',
          'DataRetentionService.java',
          'ArchitectureGuardTest.java'
        ],
        drillTo: 'safety-tx-attribution',
        controls: [
          {
            'zh-CN':
              'JsonLeafMasker + SensitiveDataMasker 先脱敏完整内容（含复数凭据键、60K 超长键异常信封），再截 200 字落入归因表。',
            'en-US':
              'JsonLeafMasker + SensitiveDataMasker scrub full text (including plural token keys and 60K-key envelopes) before storing 200-char excerpts.'
          },
          {
            'zh-CN':
              'DataRetentionService 仅在按 ID 实际删除 1 行载荷时写 model_call_payload_purges，杜绝把进行中/失败/取消误报为已清理。',
            'en-US':
              'DataRetentionService writes model_call_payload_purges only when deleting exactly 1 payload row, avoiding false PAYLOAD_PURGED states.'
          },
          {
            'zh-CN':
              'ArchitectureGuardTest 9/9 强制零环依赖、纯层隔离、studio 入度 0、零 @Lob、HTTP 客户端收口。',
            'en-US':
              'ArchitectureGuardTest (9/9) enforces DAG purity, studio in-degree 0, zero @Lob, and outbound HTTP client centralization.'
          }
        ],
        classDetails: [
          {
            className: 'JsonLeafMasker',
            sourcePath: 'backend/src/main/java/dev/workbench/framework/trace/JsonLeafMasker.java',
            summary: {
              'zh-CN': '递归脱敏 JSON 叶子敏感键、处理超长键异常并严格控长。',
              'en-US':
                'Recursively masks sensitive JSON leaves, catches oversized-key constraints, and enforces length budgets.'
            }
          },
          {
            className: 'HandoffAttributionStore',
            sourcePath: 'backend/src/main/java/dev/workbench/store/HandoffAttributionStore.java',
            summary: {
              'zh-CN': '认领预插、脱敏摘录、后缀自动机逐边保留字符统计与逐调用清理凭证查询。',
              'en-US':
                'Pre-inserts claim rows, masks excerpts, computes per-edge retained chars via suffix automaton, and queries purge proofs.'
            }
          },
          {
            className: 'DataRetentionService',
            sourcePath: 'backend/src/main/java/dev/workbench/maintenance/DataRetentionService.java',
            summary: {
              'zh-CN': '按保留策略事务性删除过期载荷并同事务写入 model_call_payload_purges。',
              'en-US':
                'Transactionally deletes expired payloads and writes matching model_call_payload_purges proofs.'
            }
          },
          {
            className: 'ArchitectureGuardTest',
            sourcePath:
              'backend/src/test/java/dev/workbench/architecture/ArchitectureGuardTest.java',
            summary: {
              'zh-CN': '9 项静态架构守卫，把所有分层与安全出站边界固化进 CI。',
              'en-US':
                '9 automated ArchUnit guardrails enforcing layering and outbound client boundaries in CI.'
            }
          }
        ],
        compatibility: [
          {
            scenario: {
              'zh-CN': 'V7-3 之前的旧运行与系统检查接收端',
              'en-US': 'Pre-V7-3 legacy runs & system-check receivers'
            },
            strategy: {
              'zh-CN':
                '缺归因行的历史运行显式标 LEGACY_ESTIMATE_ONLY + UNAVAILABLE（不伪造清理凭证）；系统检查沿 workflow_check_inputs 展示并标「不适用」。',
              'en-US':
                'Legacy runs without attribution rows report LEGACY_ESTIMATE_ONLY + UNAVAILABLE; system checks read workflow_check_inputs and mark model metrics N/A.'
            }
          }
        ]
      }
    }
  }
];

export const SAFETY_SUB_TOPICS: SafetyArchitectureTopicMeta[] = [
  {
    id: 'safety-outbound-http',
    parentId: 'production-safety-boundaries',
    group: 'production-safety',
    badge: '09.1',
    title: {
      'zh-CN': '出站 L2 HTTP 套接字固定与凭据零泄露链路',
      'en-US': 'L2 HTTP Socket Pinning & Zero-Leak Pipeline'
    },
    shortTitle: { 'zh-CN': '出站固定与零泄露', 'en-US': 'Pinned Outbound HTTP' },
    tagline: {
      'zh-CN':
        '从工具版本冻结到响应体回显擦除的 5 步安全流水线：彻底消除 DNS 重绑定窗口，确保明文凭据永不越界。',
      'en-US':
        'A 5-step outbound pipeline from frozen tool specs to response echo scrubbing, closing DNS rebinding windows and keeping plaintext secrets out of logs and prompts.'
    },
    defaultNode: 'network-interceptor',
    principles: [
      {
        title: { 'zh-CN': '单调总时限覆盖全链路', 'en-US': 'Single Monotonic Deadline' },
        body: {
          'zh-CN':
            '截止时间在 DNS 解析前起算，覆盖解析排队、等读锁、TLS 握手与响应体读完，迟到解析结果自动作废。',
          'en-US':
            'Deadline starts before DNS lookup and covers queue wait, read-lock wait, TLS, and body streaming; late DNS answers cannot send.'
        }
      },
      {
        title: { 'zh-CN': '最后一层网络拦截器裁决', 'en-US': 'Final Network Interceptor Gate' },
        body: {
          'zh-CN':
            '因 OkHttp EventListener 禁止抛异常与重入，实际对端 IP 核验和按需注密均收口在最后一个网络拦截器，覆盖新连接与池内复用连接。',
          'en-US':
            'Because OkHttp EventListeners must not throw or re-enter, peer IP verification and secret injection happen in the final network interceptor for both new and pooled sockets.'
        }
      },
      {
        title: { 'zh-CN': '响应回显与流式双防线', 'en-US': 'Bounded Stream & Echo Scrubbing' },
        body: {
          'zh-CN':
            '上限 256 KB 探测超限即刻关流；响应入模前擦除明文凭据及其 Base64、URL 编码变体。',
          'en-US':
            'Streams abort past 256 KB, and raw/Base64/URL-encoded credential echoes are scrubbed before entering model context.'
        }
      }
    ],
    nodes: {
      'frozen-spec': {
        label: { 'zh-CN': '1. 冻结工具规格', 'en-US': '1. Frozen Tool Spec' },
        role: { 'zh-CN': '发布时锁定', 'en-US': 'Locked at Publish' },
        tone: 'blue',
        intent: {
          'zh-CN':
            '发布时冻结 origin（禁 userinfo/query/fragment）、method、pathTemplate、allowedQueryKeys、timeoutMs(≤30s)、maxResponseBytes(≤256KB) 与 secretVersion，携密即强制 HTTPS。',
          'en-US':
            'Locks origin (no userinfo/query/fragment), method, pathTemplate, allowedQueryKeys, timeoutMs (≤30s), maxResponseBytes (≤256KB), and secretVersion; enforces HTTPS when credentialed.'
        },
        codeRefs: ['PrivateToolSpec.java', 'PrivateToolConfigService.java'],
        classDetails: [
          {
            className: 'PrivateToolSpec',
            sourcePath: 'backend/src/main/java/dev/workbench/framework/tool/PrivateToolSpec.java',
            summary: {
              'zh-CN': '校验 L2 配置合法性、强制携密 HTTPS 并生成规范摘要。',
              'en-US':
                'Validates L2 HTTP config, enforces HTTPS for secrets, and builds canonical digest.'
            }
          }
        ]
      },
      'dns-guard': {
        label: { 'zh-CN': '2. 单次有界 DNS 校验', 'en-US': '2. Bounded Single DNS' },
        role: { 'zh-CN': '防 SSRF / 禁回环', 'en-US': 'Anti-SSRF / No Loopback' },
        tone: 'green',
        intent: {
          'zh-CN':
            '按 URI 组件逐段编码并验 query 白名单，在 2 线程/16 队列有界池内单次解析全部 A/AAAA 记录，永久拒绝回环、私网、链路本地与云元数据段。',
          'en-US':
            'Encodes path segments, allowlists query keys, resolves A/AAAA once in a 2-thread/16-queue pool, and permanently rejects loopback, private, link-local, and cloud metadata ranges.'
        },
        codeRefs: ['ToolHttpRequestGuard.java', 'OutboundUrlGuard.java'],
        classDetails: [
          {
            className: 'ToolHttpRequestGuard',
            sourcePath:
              'backend/src/main/java/dev/workbench/framework/outbound/ToolHttpRequestGuard.java',
            summary: {
              'zh-CN':
                '产出不可变 ValidatedTarget(uri, host, pinnedAddresses)，队列满或超时即刻拒绝。',
              'en-US':
                'Produces immutable ValidatedTarget(uri, host, pinnedAddresses) and fails fast on full queue or deadline.'
            }
          }
        ]
      },
      'timed-lock-https': {
        label: { 'zh-CN': '3. 限时读锁与二次 HTTPS', 'en-US': '3. Timed Read Lock & HTTPS' },
        role: { 'zh-CN': '撤销感知 · 无事务', 'en-US': 'Revocation-Aware' },
        tone: 'amber',
        intent: {
          'zh-CN':
            '按剩余单调预算 tryLock 工具读锁，校验 secret_version 未撤销，并仅凭 secretVersion != null 做二次 HTTPS 预检（此时尚不解密）；网络期间不持 DB 事务。',
          'en-US':
            'Acquires tool read lock within remaining monotonic budget, verifies secret_version is live, and performs the secondary HTTPS precheck using only secretVersion != null (no decryption yet), with zero DB transaction held.'
        },
        codeRefs: ['HttpPrivateToolAdapter.java', 'PrivateToolSecretService.java'],
        classDetails: [
          {
            className: 'HttpPrivateToolAdapter',
            sourcePath:
              'backend/src/main/java/dev/workbench/infrastructure/agentscope/HttpPrivateToolAdapter.java',
            summary: {
              'zh-CN': '统筹截止时间、限时读锁、二次 HTTPS 拦截与错误文案安全收敛。',
              'en-US':
                'Coordinates deadline, timed read lock, secondary HTTPS check, and safe error mapping.'
            }
          }
        ]
      },
      'network-interceptor': {
        label: { 'zh-CN': '4. 网络拦截器核验对端后注密', 'en-US': '4. Peer Check & Secret Inject' },
        role: { 'zh-CN': '套接字层硬拦截', 'en-US': 'Socket-Layer Gate' },
        tone: 'red',
        intent: {
          'zh-CN':
            'OkHttp 强制 Proxy.NO_PROXY、禁重定向与自定义 PinnedDns；最后一个网络拦截器核验 origin 与 chain.connection().socket().inetAddress 全部匹配后，才触发懒加载 credentials.get() 解密并注入 Header；失败路径解密次数为 0。',
          'en-US':
            'OkHttp enforces Proxy.NO_PROXY, no redirects, and PinnedDns; only after the final network interceptor verifies origin and live socket peer IP does it trigger lazy credentials.get() decryption and header injection, so failure paths decrypt zero times.'
        },
        codeRefs: ['PinnedOutboundHttpClient.java', 'ArchitectureGuardTest.java'],
        classDetails: [
          {
            className: 'PinnedOutboundHttpClient',
            sourcePath:
              'backend/src/main/java/dev/workbench/framework/outbound/PinnedOutboundHttpClient.java',
            summary: {
              'zh-CN':
                '确保新连接与池内复用连接均经对端校验；不匹配直接抛 SendFailure，发送 0 请求。',
              'en-US':
                'Verifies peer IP on both new and pooled sockets; mismatch throws SendFailure with 0 requests sent.'
            }
          }
        ]
      },
      'bounded-scrub': {
        label: { 'zh-CN': '5. 256 KB 流式限流与回显擦除', 'en-US': '5. 256 KB Cap & Echo Scrub' },
        role: { 'zh-CN': '防 OOM 与响应泄密', 'en-US': 'Anti-OOM & Redaction' },
        tone: 'purple',
        intent: {
          'zh-CN':
            'BoundedHttpBodyReader 读至上限 + 1 字节即刻关流丢弃正文；redactCredentials() 擦除响应体中回显的明文凭据及其 Base64、URL 编码变体，再返回模型。',
          'en-US':
            'BoundedHttpBodyReader aborts at limit + 1 bytes; redactCredentials() strips raw, Base64, and URL-encoded credential echoes before returning to the model.'
        },
        codeRefs: ['BoundedHttpBodyReader.java', 'HttpPrivateToolAdapter.java'],
        classDetails: [
          {
            className: 'BoundedHttpBodyReader',
            sourcePath:
              'backend/src/main/java/dev/workbench/framework/outbound/BoundedHttpBodyReader.java',
            summary: {
              'zh-CN': '流式硬截断响应体，超限直接丢弃并返回超限标记。',
              'en-US': 'Streams response with hard byte ceiling and discards body on overflow.'
            }
          }
        ]
      }
    }
  },
  {
    id: 'safety-approval-rotation',
    parentId: 'production-safety-boundaries',
    group: 'production-safety',
    badge: '09.2',
    title: {
      'zh-CN': 'Gate 5.5 双摘要审批与凭据轮换并发锁模型',
      'en-US': 'Gate 5.5 Dual-Digest Approval & Rotation Locking'
    },
    shortTitle: { 'zh-CN': '双摘要审批与轮换锁', 'en-US': 'Approvals & Rotation' },
    tagline: {
      'zh-CN':
        '审批单绑定工具规格摘要与生效参数摘要，轮换写锁包裹数据库提交，彻底消灭“改配重放”与“暂停期间换密偷跑”。',
      'en-US':
        'Binds approvals to both tool spec and effective args digests while wrapping secret rotation commits inside write locks.'
    },
    defaultNode: 'rotation-lock',
    principles: [
      {
        title: { 'zh-CN': '拒绝不写生效摘要', 'en-US': 'No Effective Digest on Reject' },
        body: {
          'zh-CN':
            '仅批准/改参批准在条件更新中落 final_args_sha256，防止未生效参数伪装成已批准记录。',
          'en-US':
            'Only approve decisions populate final_args_sha256; rejected or expired rows stay NULL.'
        }
      },
      {
        title: { 'zh-CN': '写锁必须包住事务提交', 'en-US': 'Write Lock Spans Commit' },
        body: {
          'zh-CN':
            '用 TransactionTemplate 替代代理 @Transactional 放锁外，保证释放写锁瞬间数据库提交已对所有读锁可见。',
          'en-US':
            'TransactionTemplate inside writeLock ensures commit visibility before any subsequent reader acquires readLock.'
        }
      },
      {
        title: { 'zh-CN': 'V1 兼容不弱化 V2', 'en-US': 'V1 Compatibility Without Weakening V2' },
        body: {
          'zh-CN':
            'V2/MCP 工具遇到库内空摘要或规格不符一律强制重建审批，只有双侧均空的历史 V1 沿用旧复用逻辑。',
          'en-US':
            'Any V2/MCP tool hitting NULL or mismatched digests forces re-approval; only legacy both-empty V1 rows reuse.'
        }
      }
    ],
    nodes: {
      'risk-floor': {
        label: { 'zh-CN': '1. 策略风险 ∪ 契约下限', 'en-US': '1. Risk Policy ∪ Grant Floor' },
        role: { 'zh-CN': '风险抬升', 'en-US': 'Risk Elevation' },
        tone: 'blue',
        intent: {
          'zh-CN':
            '最终风险 = max(ConservativeToolRiskPolicy, grant.minimumRiskLevel())；私有 WRITE、L2 POST/PUT 及漂移 MCP 强制 HIGH 进入 Gate 5.5。',
          'en-US':
            'Final risk = max(ConservativeToolRiskPolicy, grant.minimumRiskLevel()); private WRITE, L2 POST/PUT, and drifted MCP force HIGH into Gate 5.5.'
        },
        codeRefs: ['ConservativeToolRiskPolicy.java', 'EffectiveToolGrant.java']
      },
      'dual-digest': {
        label: { 'zh-CN': '2. 双摘要原子落库', 'en-US': '2. Dual-Digest Persistence' },
        role: { 'zh-CN': '防篡改绑定', 'en-US': 'Tamper Binding' },
        tone: 'amber',
        intent: {
          'zh-CN':
            '建单落 tool_spec_sha256；批准时由 decideIfPendingWithDigest 同次条件更新按 CanonicalJson 写入生效参数 final_args_sha256。',
          'en-US':
            'Stores tool_spec_sha256 at request creation and canonical final_args_sha256 atomically upon approval.'
        },
        codeRefs: ['ToolApprovalService.java', 'CanonicalJson.java']
      },
      'reuse-recheck': {
        label: { 'zh-CN': '3. 复用复核与改参四重交集', 'en-US': '3. Reuse & Edited Re-Check' },
        role: { 'zh-CN': 'Gate 5 二次拦截', 'en-US': 'Edited Scope Gate' },
        tone: 'green',
        intent: {
          'zh-CN':
            '复用前重算实际生效参数摘要并逐字比对 specSha256；改参批准取编辑后参数重跑四重路径交集校验，越界立拒。',
          'en-US':
            'Recomputes effective args digest and specSha256 before reuse; edited args re-run the full 4-way path intersection.'
        },
        codeRefs: ['ToolApprovalService.java', 'ToolGateway.java']
      },
      'rotation-lock': {
        label: { 'zh-CN': '4. 写锁包提交原子轮换', 'en-US': '4. Lock-Wrapped Rotation' },
        role: { 'zh-CN': '并发临界区', 'en-US': 'Concurrency Critical Section' },
        tone: 'red',
        intent: {
          'zh-CN':
            '按 toolId 取 ReentrantReadWriteLock 写锁，在 TransactionTemplate 内原子撤销旧凭据、写入新凭据并发布新工具版本；提交完成后才释放写锁。',
          'en-US':
            'Holds per-tool writeLock across TransactionTemplate to revoke old secret, insert new secret, and publish new tool version atomically before unlocking.'
        },
        codeRefs: ['PrivateToolSecretService.java', 'PrivateToolConfigService.java']
      },
      'inflight-isolation': {
        label: { 'zh-CN': '5. 在途隔离与暂停恢复拒发', 'en-US': '5. In-Flight Isolation' },
        role: { 'zh-CN': '0 偷跑保证', 'en-US': 'Zero Stale Sends' },
        tone: 'purple',
        intent: {
          'zh-CN':
            '先持读锁的在途请求自然完成；轮换提交后，即便同一运行此前已批准并暂停，恢复时仍被 requireLive() 阻断并返 CREDENTIAL_VERSION_REVOKED（0 HTTP）。',
          'en-US':
            'Already-locked in-flight calls finish cleanly; paused runs resumed after rotation hit requireLive() and abort with CREDENTIAL_VERSION_REVOKED (0 HTTP).'
        },
        codeRefs: ['HttpPrivateToolAdapter.java', 'PrivateToolSecretService.java']
      }
    }
  },
  {
    id: 'safety-tx-attribution',
    parentId: 'production-safety-boundaries',
    group: 'production-safety',
    badge: '09.3',
    title: {
      'zh-CN': '蓝图原子启动、v9 现场重算与玻璃盒诚实降级',
      'en-US': 'Atomic Blueprint Launch, Live v9 & Honest Degradation'
    },
    shortTitle: { 'zh-CN': '原子启动与诚实归因', 'en-US': 'Atomic Launch & Attribution' },
    tagline: {
      'zh-CN':
        '从蓝图子表校验、提交后派发到交接脱敏、后缀自动机逐边归因和逐调用清理凭证的端到端真相闭环。',
      'en-US':
        'End-to-end truth pipeline from normalized blueprint validation and after-commit dispatch to redacted attribution and per-call purge proofs.'
    },
    defaultNode: 'tx-dispatch',
    principles: [
      {
        title: { 'zh-CN': '权威子表 + 现场重算', 'en-US': 'Normalized Tables & Live Digest' },
        body: {
          'zh-CN':
            '拒绝直接反序列化缓存 JSON 或轻信库内摘要列，启动与执行前均从权威正文现场重算防篡改。',
          'en-US':
            'Never trusts cached snapshot JSON or stored digest columns; recomputes hashes from authoritative rows before launch and execution.'
        }
      },
      {
        title: { 'zh-CN': '未提交零派发', 'en-US': 'Zero Dispatch on Rollback' },
        body: {
          'zh-CN':
            '物化、幂等键与 dispatchAfterCommit 处于同一事务，外层回滚保证 0 落库、0 后台派发。',
          'en-US':
            'Materialization, idempotency, and dispatchAfterCommit share one transaction so rollback guarantees 0 rows and 0 dispatches.'
        }
      },
      {
        title: { 'zh-CN': '诚实展示未知、绝不脑补', 'en-US': 'Honest Unknowns, Never Fabricated' },
        body: {
          'zh-CN':
            '有清理凭证才报 PAYLOAD_PURGED，缺归因报 LEGACY_ESTIMATE_ONLY，检查接收端报 NOT_APPLICABLE。',
          'en-US':
            'Reports PAYLOAD_PURGED only with purge proof, LEGACY_ESTIMATE_ONLY on legacy runs, and NOT_APPLICABLE on system checks.'
        }
      }
    ],
    nodes: {
      'subtable-glob': {
        label: { 'zh-CN': '1. 子表重算与授权集 Glob', 'en-US': '1. Child Tables & Glob Expand' },
        role: { 'zh-CN': '防篡改入口', 'en-US': 'Authoritative Input' },
        tone: 'blue',
        intent: {
          'zh-CN':
            '从 workflow_blueprint_nodes/edges/revision_edges 重建图并核验 graph_sha256；仅在工作区已授权文件集内展开 Glob，校验写集互斥与独立无读权审查。',
          'en-US':
            'Rebuilds graph from normalized child tables against graph_sha256; expands globs strictly inside authorized files and verifies disjoint writes.'
        },
        codeRefs: ['BlueprintLaunchService.java', 'BlueprintGraph.java']
      },
      'tx-dispatch': {
        label: { 'zh-CN': '2. 单事务物化与提交后派发', 'en-US': '2. Single-Tx After-Commit' },
        role: { 'zh-CN': '原子派发边界', 'en-US': 'Atomic Dispatch' },
        tone: 'green',
        intent: {
          'zh-CN':
            '冻结模型/预算/定价与预设断点同事务落库，经 RunDispatchService.dispatchAfterCommit 注册提交后派发；并发幂等冲突回滚后查回胜者（同参复用/异参 409）。',
          'en-US':
            'Persists frozen models, budgets, pricing, breakpoints, and idempotency in one transaction and dispatches strictly after commit; concurrent duplicates recover winner or 409.'
        },
        codeRefs: ['BlueprintLaunchService.java', 'RunService.java', 'RunDispatchService.java']
      },
      'v9-guard': {
        label: { 'zh-CN': '3. v9 现场重算与分叉保真', 'en-US': '3. Live v9 & Fork Fidelity' },
        role: { 'zh-CN': '执行期防篡改', 'en-US': 'Runtime Integrity' },
        tone: 'purple',
        intent: {
          'zh-CN':
            '有边契约时启用 workflow-graph-v9：从 contract_json 现场重算摘要并绑定蓝图来源与节点模型覆盖；无契约历史计划保持 v1–v8 逐字节不变。',
          'en-US':
            'Enables workflow-graph-v9 when contracts exist, recomputing contract_json with source & model overrides; legacy plans stay byte-identical on v1–v8.'
        },
        codeRefs: ['PlanGraphFingerprint.java', 'PlanExecutionGuard.java', 'RunForkService.java']
      },
      'masked-attribution': {
        label: {
          'zh-CN': '4. 先脱敏摘录与后缀自动机归因',
          'en-US': '4. Masked Excerpt & SAM Attribution'
        },
        role: { 'zh-CN': '逐边精准归因', 'en-US': 'Per-Edge Attribution' },
        tone: 'amber',
        intent: {
          'zh-CN':
            '认领同事务预插 ACCEPTED_NO_MODEL_CALL（完整文本先经 JsonLeafMasker 脱敏再截 200 字）；首次请求交付模型前按 Msg 消息边界与单行逐条隔离，再按 dependencyNodeId 定位到单条依赖交付区段用后缀自动机区间并集统计保留字符；依赖标记丢失、边界不可证或在截断回退解码未闭合 JSON 字符串前缀时遇尾部转义或孤立 UTF-16 代理项立即停计，绝不跨消息借用，历史缺归因行诚实降级。',
          'en-US':
            'Pre-inserts ACCEPTED_NO_MODEL_CALL with JsonLeafMasker-scrubbed 200-char excerpts; isolates first-call attribution per Msg and per line before locating each dependencyNodeId section via suffix-automaton interval union, stops immediately when markers are missing or while decoding truncated unclosed JSON string prefixes upon truncated escapes or unpaired UTF-16 surrogates, never borrows across messages, and degrades honestly for legacy rows.'
        },
        codeRefs: ['HandoffAttributionStore.java', 'JsonLeafMasker.java']
      },
      'purge-projection': {
        label: { 'zh-CN': '5. 逐调用清理凭证与四态投影', 'en-US': '5. Purge Proof & 4-State View' },
        role: { 'zh-CN': '诚实降级展示', 'en-US': 'Honest Degradation' },
        tone: 'green',
        intent: {
          'zh-CN':
            'DataRetentionService 同事务删 1 行写 1 条 model_call_payload_purges；HandoffEdgeProjector 先验归属再按成对参数返回 AVAILABLE / PAYLOAD_PURGED / UNAVAILABLE / NOT_APPLICABLE 及同尝试双端漏斗差集。',
          'en-US':
            'DataRetentionService writes model_call_payload_purges atomically per deleted row; HandoffEdgeProjector checks ownership and projects exact 4-state availability plus dual-end tool funnel diffs.'
        },
        codeRefs: ['DataRetentionService.java', 'HandoffEdgeProjector.java']
      }
    }
  }
];

export const SAFETY_TOPIC_IDS = new Set([
  ...SAFETY_MAIN_TOPICS.map(t => t.id),
  ...SAFETY_SUB_TOPICS.map(t => t.id)
]);
