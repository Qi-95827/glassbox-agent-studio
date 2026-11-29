/**
 * 工作室画布的纯函数层：节点标识生成、草稿增删改、以及资产到节点的映射。
 *
 * <p>这一层刻意不依赖 React / React Flow / MUI：页面、画布与检查器都调用它，单测也直接覆盖它。
 * 所有函数都是不可变更新，避免画布与检查器各自持有一份可变草稿后互相覆盖。
 */

import type {
  StudioAgentKind,
  StudioDraft,
  StudioEdge,
  StudioNode,
  StudioRevisionEdge,
  StudioScope,
  StudioSemanticRole
} from '../../types/studio';

/** 后端节点标识正则（`BlueprintGraph.validate`）。 */
export const STUDIO_KEY_PATTERN = /^[a-z0-9_-]{1,64}$/;

/** 后端节点上限（`MAX_NODES`）。 */
export const STUDIO_MAX_NODES = 8;

/** 后端反思回边上限（`MAX_REVISIONS`）。 */
export const STUDIO_MAX_REVISIONS = 3;

/** 节点标识最大长度。 */
const KEY_MAX_LENGTH = 64;

/** 可拖入画布的资产：已发布私有 Agent，或系统内置角色。 */
export interface StudioAgentAsset {
  /** 资产种类：私有 Agent 与内置角色共用同一个投放通道。 */
  kind: 'private-agent' | 'builtin-role';
  id: string;
  name: string;
  version: number;
  permissionRole: string;
  description?: string | null;
}

/** 内置角色资产的三元组；与后端 `AGENT_KINDS` 中非 `private` 的取值一致。 */
export interface StudioBuiltinRole {
  kind: Exclude<StudioAgentKind, 'private'>;
  labelKey: string;
  semanticRole: StudioSemanticRole;
  descriptionKey: string;
}

/**
 * 内置角色清单。
 *
 * <p>必须提供它们：后端要求「写入节点必须有直接下游、且不读取工作区的独立审查节点」，而私有 Agent 节点的
 * `agentKind` 固定是 `private`，无法满足该规则。内置角色节点使用 `builtin:<kind>` 作为定义引用，
 * 启动时后端按角色解析真实定义（`BlueprintLaunchService.definitionRef`）。
 */
export const STUDIO_BUILTIN_ROLES: StudioBuiltinRole[] = [
  {
    kind: 'analyst',
    labelKey: 'studio.asset.role.analyst',
    semanticRole: 'WORKER',
    descriptionKey: 'studio.asset.role.analystHint'
  },
  {
    kind: 'coder',
    labelKey: 'studio.asset.role.coder',
    semanticRole: 'WORKER',
    descriptionKey: 'studio.asset.role.coderHint'
  },
  {
    kind: 'reviewer',
    labelKey: 'studio.asset.role.reviewer',
    semanticRole: 'REVIEWER',
    descriptionKey: 'studio.asset.role.reviewerHint'
  }
];

/** 空草稿：新建蓝图的初始状态。 */
export function emptyDraft(): StudioDraft {
  return {
    name: '',
    description: '',
    requiredScope: 'TEXT_ONLY',
    maxAttempts: 1,
    nodes: [],
    edges: [],
    revisionEdges: []
  };
}

/** 把服务端草稿补齐成本地可编辑形状：历史行可能缺集合字段。 */
export function normalizeDraft(draft: StudioDraft | null | undefined): StudioDraft {
  if (!draft) return emptyDraft();
  return {
    name: draft.name ?? '',
    description: draft.description ?? '',
    requiredScope: draft.requiredScope ?? 'TEXT_ONLY',
    maxAttempts: draft.maxAttempts ?? 1,
    nodes: (draft.nodes ?? []).map(node => ({
      ...node,
      readPatterns: node.readPatterns ?? [],
      writePatterns: node.writePatterns ?? [],
      outputs: node.outputs ?? [],
      budget: node.budget ?? null,
      modelOverride: node.modelOverride ?? null,
      definitionId: node.definitionId ?? null,
      definitionVersion: node.definitionVersion ?? null,
      posX: node.posX ?? 0,
      posY: node.posY ?? 0
    })),
    edges: (draft.edges ?? []).map(edge => ({
      ...edge,
      handoffContract: edge.handoffContract ?? null
    })),
    revisionEdges: (draft.revisionEdges ?? []).map(edge => ({ ...edge }))
  };
}

/** 从任意文本生成合法标识片段：只保留 `[a-z0-9]`，其余折叠成单个连字符。 */
export function slugKey(source: string): string {
  const normalized = String(source ?? '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '');
  return normalized || 'node';
}

/**
 * 生成唯一节点标识。
 *
 * <p>结果必须满足后端的 `[a-z0-9_-]{1,64}`；重名只在末尾追加 `-2`、`-3`…，并保证追加后仍不超长。
 */
export function uniqueNodeKey(base: string, existing: Iterable<string>): string {
  const taken = new Set(existing);
  const seed = slugKey(base).slice(0, KEY_MAX_LENGTH);
  if (!taken.has(seed)) return seed;
  for (let suffix = 2; suffix < 1000; suffix += 1) {
    const tail = `-${suffix}`;
    const candidate = `${seed.slice(0, KEY_MAX_LENGTH - tail.length)}${tail}`;
    if (!taken.has(candidate)) return candidate;
  }
  return `${seed.slice(0, KEY_MAX_LENGTH - 5)}-copy`;
}

/**
 * 节点标识的优选来源。
 *
 * <p>中文名经 `slugKey` 只会得到 `node`，此时退回资产 ID（内置角色是角色名、私有 Agent 是稳定 ID），
 * 否则整张图会变成 `node`、`node-2`… 这类看不出含义的标识。
 */
function keyBaseFor(asset: StudioAgentAsset, builtin: boolean): string {
  const preferred = builtin ? asset.id : asset.name || asset.id;
  const slug = slugKey(preferred);
  if (slug !== 'node') return slug;
  return slugKey(asset.id) || 'node';
}

/** 私有 Agent 节点的画布语义角色：只影响视觉分组。 */
export function semanticRoleForPermission(permissionRole: string): StudioSemanticRole {
  return String(permissionRole ?? '').toUpperCase() === 'REVIEWER' ? 'REVIEWER' : 'WORKER';
}

/** 把资产映射成节点；`posX/posY` 使用画布坐标并取整。 */
export function nodeFromAsset(
  asset: StudioAgentAsset,
  position: { x: number; y: number },
  existingKeys: Iterable<string>
): StudioNode {
  const builtin = asset.kind === 'builtin-role';
  const agentKind: StudioAgentKind | string = builtin ? String(asset.id) : 'private';
  return {
    key: uniqueNodeKey(keyBaseFor(asset, builtin), existingKeys),
    label: asset.name,
    semanticRole: builtin
      ? (STUDIO_BUILTIN_ROLES.find(role => role.kind === asset.id)?.semanticRole ?? 'WORKER')
      : semanticRoleForPermission(asset.permissionRole),
    agentKind,
    definitionId: builtin ? `builtin:${asset.id}` : asset.id,
    definitionVersion: asset.version,
    readPatterns: [],
    writePatterns: [],
    outputs: [],
    budget: null,
    modelOverride: null,
    breakpointBefore: false,
    posX: Math.round(position.x),
    posY: Math.round(position.y)
  };
}

/** 追加节点；超过上限时不追加并返回原草稿（调用方负责提示）。 */
export function addNode(draft: StudioDraft, node: StudioNode): StudioDraft {
  if (draft.nodes.length >= STUDIO_MAX_NODES) return draft;
  if (draft.nodes.some(item => item.key === node.key)) return draft;
  return { ...draft, nodes: [...draft.nodes, node] };
}

/** 局部更新节点。 */
export function patchNode(
  draft: StudioDraft,
  key: string,
  patch: Partial<StudioNode>
): StudioDraft {
  return {
    ...draft,
    nodes: draft.nodes.map(node => (node.key === key ? { ...node, ...patch } : node))
  };
}

/**
 * 删除节点，并同步清理所有引用它的边与反思回边。
 *
 * <p>不清理会留下指向不存在节点的边，校验结果会变成一串 `EDGE_UNKNOWN_NODE`，掩盖真正的问题。
 */
export function removeNode(draft: StudioDraft, key: string): StudioDraft {
  return {
    ...draft,
    nodes: draft.nodes.filter(node => node.key !== key),
    edges: draft.edges.filter(edge => edge.from !== key && edge.to !== key),
    revisionEdges: draft.revisionEdges.filter(edge => edge.reviewer !== key && edge.target !== key)
  };
}

/** 边标识：画布与检查器共用 `from:to` 约定。 */
export function edgeId(from: string, to: string): string {
  return `${from}:${to}`;
}

/** 按标识查节点。 */
export function findNode(draft: StudioDraft, key: string | null): StudioNode | null {
  if (!key) return null;
  return draft.nodes.find(node => node.key === key) ?? null;
}

/** 按 `from:to` 查边。 */
export function findEdge(draft: StudioDraft, id: string | null): StudioEdge | null {
  if (!id) return null;
  const [from, to] = splitEdgeId(id);
  return draft.edges.find(edge => edge.from === from && edge.to === to) ?? null;
}

/** 解析 `from:to`；节点标识本身不含 `:`，所以按第一个冒号切分即可。 */
export function splitEdgeId(id: string): [string, string] {
  const index = String(id ?? '').indexOf(':');
  if (index < 0) return ['', ''];
  return [id.slice(0, index), id.slice(index + 1)];
}

/**
 * 新增交接边。
 *
 * <p>自环与重复边直接忽略：两种都会让校验失败，但用户在当前动作里无法修复，静默跳过更符合直觉。
 */
export function addHandoffEdge(
  draft: StudioDraft,
  from: string,
  to: string
): { draft: StudioDraft; added: boolean } {
  if (!from || !to || from === to) return { draft, added: false };
  const known = new Set(draft.nodes.map(node => node.key));
  if (!known.has(from) || !known.has(to)) return { draft, added: false };
  if (draft.edges.some(edge => edge.from === from && edge.to === to)) {
    return { draft, added: false };
  }
  const edge: StudioEdge = {
    from,
    to,
    handoffContract: null,
    breakpointOnHandoff: false
  };
  return { draft: { ...draft, edges: [...draft.edges, edge] }, added: true };
}

/** 局部更新边。 */
export function patchEdge(draft: StudioDraft, id: string, patch: Partial<StudioEdge>): StudioDraft {
  const [from, to] = splitEdgeId(id);
  return {
    ...draft,
    edges: draft.edges.map(edge =>
      edge.from === from && edge.to === to ? { ...edge, ...patch } : edge
    )
  };
}

/** 删除交接边，并清掉依赖它的反思回边（反思回边必须走直接边）。 */
export function removeEdge(draft: StudioDraft, id: string): StudioDraft {
  const [from, to] = splitEdgeId(id);
  return {
    ...draft,
    edges: draft.edges.filter(edge => !(edge.from === from && edge.to === to)),
    revisionEdges: draft.revisionEdges.filter(
      edge => !(edge.reviewer === from && edge.target === to)
    )
  };
}

/**
 * 写入或更新反思回边。
 *
 * <p>同一审查节点只允许一条回边（后端 `REVISION_EDGE_DUPLICATE_REVIEWER`），所以按 reviewer 去重后替换。
 */
export function upsertRevisionEdge(
  draft: StudioDraft,
  reviewer: string,
  target: string,
  maxRevisions: number
): StudioDraft {
  const bounded = Math.min(
    STUDIO_MAX_REVISIONS,
    Math.max(1, Number.isFinite(maxRevisions) ? Math.round(maxRevisions) : 1)
  );
  const next: StudioRevisionEdge = { reviewer, target, maxRevisions: bounded };
  const rest = draft.revisionEdges.filter(edge => edge.reviewer !== reviewer);
  return { ...draft, revisionEdges: [...rest, next] };
}

/** 删除某审查节点的反思回边。 */
export function removeRevisionEdge(draft: StudioDraft, reviewer: string): StudioDraft {
  return {
    ...draft,
    revisionEdges: draft.revisionEdges.filter(edge => edge.reviewer !== reviewer)
  };
}

/** 查某个审查节点已有回边。 */
export function findRevisionEdge(
  draft: StudioDraft,
  reviewer: string,
  target: string
): StudioRevisionEdge | null {
  return (
    draft.revisionEdges.find(edge => edge.reviewer === reviewer && edge.target === target) ?? null
  );
}

/** 反思回边是否满足后端规则：审查方是 reviewer、目标可写、两者已有直接边。 */
export function canAddRevisionEdge(draft: StudioDraft, reviewer: string, target: string): boolean {
  const from = findNode(draft, reviewer);
  const to = findNode(draft, target);
  if (!from || !to) return false;
  const reviewerKind = String(from.agentKind ?? '').toLowerCase();
  const targetKind = String(to.agentKind ?? '').toLowerCase();
  if (reviewerKind !== 'reviewer') return false;
  if (targetKind !== 'coder' && targetKind !== 'analyst') return false;
  return draft.edges.some(edge => edge.from === reviewer && edge.to === target);
}

/** 授权范围选项。 */
export const STUDIO_SCOPES: StudioScope[] = [
  'TEXT_ONLY',
  'WORKSPACE_READ_ONLY',
  'WORKSPACE_WRITE_AUTHORIZED'
];

/** 语义角色选项。 */
export const STUDIO_SEMANTIC_ROLES: StudioSemanticRole[] = ['COORDINATOR', 'WORKER', 'REVIEWER'];

/** 文本域 → 去空行列表（路径、产物、约束都用它）。 */
export function linesToValues(text: string): string[] {
  return String(text ?? '')
    .split(/\r?\n|,/)
    .map(item => item.trim())
    .filter(Boolean);
}

/** 列表 → 多行文本（检查器输入框回填）。 */
export function valuesToLines(values: string[] | null | undefined): string {
  return (values ?? []).join('\n');
}

/**
 * 授权范围文案。
 *
 * <p>翻译函数在缺键时原样返回键名，因此这里显式回退到线上枚举名，避免界面出现 `studio.scope.*`。
 */
export function scopeLabel(
  scope: string,
  t: (key: string, params?: Record<string, unknown>) => string
): string {
  const key = `studio.scope.${scope}`;
  const label = t(key);
  return label === key ? scope : label;
}
