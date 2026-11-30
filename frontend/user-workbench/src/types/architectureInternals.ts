/**
 * 生产级安全边界架构图谱与内置内核图鉴的类型契约（中英双语）。
 * 所有源码路径均指向仓库真实文件，并由 builtInInventoryDrift.test.ts 自动防漂移校验。
 */

export interface BilingualText {
  'zh-CN': string;
  'en-US': string;
}

export type DiagramTone = 'blue' | 'green' | 'amber' | 'purple' | 'red';

export interface ClassDetailEntry {
  /** Java 类名或测试类名 */
  className: string;
  /** 相对仓库根目录的真实源码路径，供漂移守卫测试校验 */
  sourcePath: string;
  /** 一句话核心职责 */
  summary: BilingualText;
}

export interface CompatibilityRuleEntry {
  /** 历史或单机兼容场景 */
  scenario: BilingualText;
  /** 不牺牲新安全边界前提下的兼容实现策略 */
  strategy: BilingualText;
}

export interface SafetyDiagramNodeMeta {
  label: BilingualText;
  role: BilingualText;
  tone: DiagramTone;
  intent: BilingualText;
  codeRefs: string[];
  drillTo?: string;
  /** 本节点施加的具体生产级安全措施 */
  controls?: BilingualText[];
  /** 对应的真实 Java 实现类与职责映射 */
  classDetails?: ClassDetailEntry[];
  /** 向后与单机兼容策略 */
  compatibility?: CompatibilityRuleEntry[];
}

export interface ArchitecturePrincipleMeta {
  title: BilingualText;
  body: BilingualText;
}

export interface SafetyArchitectureTopicMeta {
  id: string;
  parentId?: string;
  group: string;
  badge: string;
  title: BilingualText;
  shortTitle: BilingualText;
  tagline: BilingualText;
  defaultNode: string;
  principles: ArchitecturePrincipleMeta[];
  nodes: Record<string, SafetyDiagramNodeMeta>;
}

export type InventorySectionId =
  'tools' | 'agents' | 'workflows' | 'guards' | 'archunit' | 'engines' | 'migrations';

export type SafetyBoundaryId =
  | 'boundary-access'
  | 'boundary-grant'
  | 'boundary-approval'
  | 'boundary-outbound'
  | 'boundary-tx-plan'
  | 'boundary-audit';

export interface BuiltInToolInventoryItem {
  /** 精确匹配 ToolKind.java 枚举常量 */
  toolKind: string;
  displayName: BilingualText;
  category: 'builtin' | 'extension';
  effect: 'READ_ONLY' | 'WRITE' | 'READ_OR_WRITE';
  allowedRoles: string[];
  providerBean?: string;
  implementationClasses: string[];
  sourcePaths: string[];
  securityConstraints: BilingualText;
  compatibilityNote: BilingualText;
  linkedTopicId: string;
  linkedNodeId: string;
}

export interface BuiltInAgentDefItem {
  id: string;
  version: number;
  name: BilingualText;
  role: 'ANALYST' | 'CODER' | 'REVIEWER';
  declaredTools: string[];
  sourcePath: string;
  purpose: BilingualText;
}

export interface BuiltInSkillFallbackItem {
  id: string;
  name: BilingualText;
  role: 'ANALYST' | 'CODER' | 'REVIEWER';
  guidanceSummary: BilingualText;
}

export interface BuiltInWorkflowTemplateItem {
  id: string;
  version: number;
  scope: 'TEXT_ONLY' | 'WORKSPACE_READ_ONLY' | 'WORKSPACE_WRITE_AUTHORIZED' | 'WORKSPACE_BUG_FIX';
  name: BilingualText;
  topology: string;
  hasSystemCheck: boolean;
  sourcePath: string;
  description: BilingualText;
}

export interface BuiltInSystemCheckItem {
  id: string;
  className: string;
  sourcePath: string;
  stage: BilingualText;
  purpose: BilingualText;
  sandboxNote: BilingualText;
}

export interface SafetyGuardClassItem {
  id: string;
  boundaryId: SafetyBoundaryId;
  boundaryLabel: BilingualText;
  className: string;
  packageName: string;
  sourcePath: string;
  protectsAgainst: BilingualText;
  invariant: BilingualText;
  compatibility: BilingualText;
  linkedTopicId: string;
  linkedNodeId: string;
}

export interface ArchUnitRuleItem {
  /** 精确匹配 ArchitectureGuardTest.java 中的规则或夹具标识符 */
  ruleName: string;
  kind: 'archTest' | 'fixtureTest';
  sourcePath: string;
  title: BilingualText;
  constraint: BilingualText;
  regressionPrevented: BilingualText;
}

export interface RuntimeEngineItem {
  id: string;
  className: string;
  packageName: string;
  sourcePath: string;
  role: BilingualText;
  summary: BilingualText;
  linkedTopicId: string;
  linkedNodeId: string;
}

export interface MigrationMilestoneItem {
  id: string;
  h2Range: string;
  pgRange: string;
  frozen: boolean;
  title: BilingualText;
  keyTables: string[];
  governanceHighlights: BilingualText;
}

/** 实时 GET /api/agents/catalog 返回项结构 */
export interface LiveAgentCatalogSkill {
  id: string;
  name: string;
  version: number;
  guidance: string;
  contentSha256: string;
}

export interface LiveAgentCatalogRole {
  role: string;
  displayName: string;
  agentName: string;
  version: number;
  systemPrompt: string;
  declaredTools: string[];
  skills: LiveAgentCatalogSkill[];
}
