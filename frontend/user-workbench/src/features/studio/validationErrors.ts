/**
 * 蓝图校验错误码的解析与本地化。
 *
 * <p>后端只下发稳定的英文错误码（部分带明细，见 `BlueprintGraph.validate`），文案完全由前端决定。
 * 因此这里做三件事：把 `CODE:明细` 拆开、按码推出「该标红哪个节点/边」、给出 i18n 键。
 *
 * <p>未知错误码不丢弃、不猜测含义：保留原始字符串并用通用文案展示，避免把新规则误标成某条旧规则。
 */

import { edgeId } from './studioDraft';

/** 错误影响范围：节点、边，或整图。 */
export type StudioIssueTarget = 'node' | 'edge' | 'global';

/** 解析后的一条校验问题。 */
export interface StudioValidationIssue {
  /** 后端原始字符串（含明细），未知错误码时原样展示。 */
  raw: string;
  /** 稳定错误码，不含明细。 */
  code: string;
  /** 冒号后的明细原文（可能为空）。 */
  detail: string;
  target: StudioIssueTarget;
  /** 命中节点码时的节点标识。 */
  nodeKey: string | null;
  /** 命中边码时的 `from:to`。 */
  edgeKey: string | null;
  /** 该码对应的 i18n 键。 */
  messageKey: string;
  /** 是否为已知错误码。 */
  known: boolean;
}

/** 校验结果按目标归集，供画布高亮。 */
export interface StudioValidationTargets {
  nodeKeys: Set<string>;
  edgeKeys: Set<string>;
  /** 无法定位到节点/边的整图问题数量。 */
  globalCount: number;
}

interface CodeRule {
  messageKey: string;
  target: StudioIssueTarget;
}

/**
 * 已知错误码表。
 *
 * <p>与后端 `BlueprintGraph.validate` 一一对应；`BREAKPOINT_NORMALIZED_TO_RECEIVER` 属于警告而不是错误。
 */
const CODE_RULES: Record<string, CodeRule> = {
  DRAFT_REQUIRED: { messageKey: 'studio.validation.DRAFT_REQUIRED', target: 'global' },
  NAME_INVALID: { messageKey: 'studio.validation.NAME_INVALID', target: 'global' },
  DESCRIPTION_TOO_LONG: { messageKey: 'studio.validation.DESCRIPTION_TOO_LONG', target: 'global' },
  SCOPE_INVALID: { messageKey: 'studio.validation.SCOPE_INVALID', target: 'global' },
  MAX_ATTEMPTS_OUT_OF_RANGE: {
    messageKey: 'studio.validation.MAX_ATTEMPTS_OUT_OF_RANGE',
    target: 'global'
  },
  NODE_COUNT_OUT_OF_RANGE: {
    messageKey: 'studio.validation.NODE_COUNT_OUT_OF_RANGE',
    target: 'global'
  },
  NODE_KEY_INVALID: { messageKey: 'studio.validation.NODE_KEY_INVALID', target: 'global' },
  NODE_KEY_DUPLICATE: { messageKey: 'studio.validation.NODE_KEY_DUPLICATE', target: 'node' },
  NODE_LABEL_INVALID: { messageKey: 'studio.validation.NODE_LABEL_INVALID', target: 'node' },
  NODE_SEMANTIC_ROLE_INVALID: {
    messageKey: 'studio.validation.NODE_SEMANTIC_ROLE_INVALID',
    target: 'node'
  },
  NODE_AGENT_KIND_INVALID: {
    messageKey: 'studio.validation.NODE_AGENT_KIND_INVALID',
    target: 'node'
  },
  NODE_DEFINITION_MISSING: {
    messageKey: 'studio.validation.NODE_DEFINITION_MISSING',
    target: 'node'
  },
  NODE_PATTERN_LIMIT_EXCEEDED: {
    messageKey: 'studio.validation.NODE_PATTERN_LIMIT_EXCEEDED',
    target: 'node'
  },
  NODE_WRITE_WITHOUT_READ: {
    messageKey: 'studio.validation.NODE_WRITE_WITHOUT_READ',
    target: 'node'
  },
  TEXT_ONLY_CANNOT_WRITE: {
    messageKey: 'studio.validation.TEXT_ONLY_CANNOT_WRITE',
    target: 'node'
  },
  NODE_MODEL_BUDGET_OUT_OF_RANGE: {
    messageKey: 'studio.validation.NODE_MODEL_BUDGET_OUT_OF_RANGE',
    target: 'node'
  },
  NODE_TOOL_BUDGET_OUT_OF_RANGE: {
    messageKey: 'studio.validation.NODE_TOOL_BUDGET_OUT_OF_RANGE',
    target: 'node'
  },
  NODE_WRITE_REQUIRES_INDEPENDENT_REVIEW: {
    messageKey: 'studio.validation.NODE_WRITE_REQUIRES_INDEPENDENT_REVIEW',
    target: 'node'
  },
  EDGE_MISSING_ENDPOINT: {
    messageKey: 'studio.validation.EDGE_MISSING_ENDPOINT',
    target: 'global'
  },
  EDGE_UNKNOWN_NODE: { messageKey: 'studio.validation.EDGE_UNKNOWN_NODE', target: 'edge' },
  EDGE_SELF_LOOP: { messageKey: 'studio.validation.EDGE_SELF_LOOP', target: 'node' },
  EDGE_DUPLICATE: { messageKey: 'studio.validation.EDGE_DUPLICATE', target: 'edge' },
  GRAPH_HAS_CYCLE: { messageKey: 'studio.validation.GRAPH_HAS_CYCLE', target: 'global' },
  REVISION_EDGE_REQUIRED: {
    messageKey: 'studio.validation.REVISION_EDGE_REQUIRED',
    target: 'global'
  },
  REVISION_EDGE_UNKNOWN_NODE: {
    messageKey: 'studio.validation.REVISION_EDGE_UNKNOWN_NODE',
    target: 'edge'
  },
  REVISION_EDGE_REVIEWER_NOT_REVIEWER: {
    messageKey: 'studio.validation.REVISION_EDGE_REVIEWER_NOT_REVIEWER',
    target: 'node'
  },
  REVISION_EDGE_TARGET_NOT_WRITABLE: {
    messageKey: 'studio.validation.REVISION_EDGE_TARGET_NOT_WRITABLE',
    target: 'node'
  },
  REVISION_EDGE_NOT_DIRECT: {
    messageKey: 'studio.validation.REVISION_EDGE_NOT_DIRECT',
    target: 'edge'
  },
  REVISION_EDGE_COUNT_OUT_OF_RANGE: {
    messageKey: 'studio.validation.REVISION_EDGE_COUNT_OUT_OF_RANGE',
    target: 'node'
  },
  REVISION_EDGE_DUPLICATE_REVIEWER: {
    messageKey: 'studio.validation.REVISION_EDGE_DUPLICATE_REVIEWER',
    target: 'node'
  },
  /**
   * 启动阶段（`BlueprintLaunchService.literal`）的错误码，校验接口不会返回。
   *
   * <p>明细是「哪个节点的哪种模式含通配符」的整句，不是节点标识，因此按整图问题处理，
   * 把明细交给文案而不是硬当成 `nodeKey`。
   */
  GLOB_NOT_SUPPORTED: { messageKey: 'studio.validation.GLOB_NOT_SUPPORTED', target: 'global' },
  /** 校验通过时的提示：所有边断点都已归一为接收节点的断点。 */
  BREAKPOINT_NORMALIZED_TO_RECEIVER: {
    messageKey: 'studio.validation.BREAKPOINT_NORMALIZED_TO_RECEIVER',
    target: 'global'
  }
};

/** 已知警告码：发布前提示「边断点会归一为接收节点启动前」。 */
export const STUDIO_WARNING_CODES = ['BREAKPOINT_NORMALIZED_TO_RECEIVER'] as const;

/** 未知错误码使用的通用文案键。 */
export const UNKNOWN_ISSUE_KEY = 'studio.validation.UNKNOWN';

/** 拆分 `CODE:明细`；明细里可能还有 `->`，这里只按第一个冒号切分。 */
export function splitIssueCode(raw: string): { code: string; detail: string } {
  const text = String(raw ?? '');
  // 服务端写接口用全角冒号拼接消息（如 `GLOB_NOT_SUPPORTED：…`），校验接口用半角；
  // 两种都要能拆，否则本地化会整段退化成原始消息。
  const ascii = text.indexOf(':');
  const wide = text.indexOf('：');
  const candidates = [ascii, wide].filter(index => index >= 0);
  if (candidates.length === 0) return { code: text, detail: '' };
  const index = Math.min(...candidates);
  // 全角与半角冒号都只占一个 UTF-16 码元，明细都从下一个位置开始。
  return { code: text.slice(0, index), detail: text.slice(index + 1) };
}

/** 从 `from->to` 明细里取边端点。 */
function parseEdgeDetail(detail: string): { from: string; to: string } | null {
  const index = detail.indexOf('->');
  if (index < 0) return null;
  return { from: detail.slice(0, index), to: detail.slice(index + 2) };
}

/**
 * 解析一条校验错误。
 *
 * <p>规则只负责「标红谁」：所有 `NODE_*:<key>` 指向节点；`EDGE_*` 的 `<from>-><to>` 指向边；
 * 无法定位的码一律按整图问题处理，绝不把明细硬塞成节点标识。
 */
export function parseValidationIssue(raw: string): StudioValidationIssue {
  const { code, detail } = splitIssueCode(raw);
  const rule = CODE_RULES[code];
  const base: StudioValidationIssue = {
    raw: String(raw ?? ''),
    code,
    detail,
    target: rule?.target ?? 'global',
    nodeKey: null,
    edgeKey: null,
    messageKey: rule?.messageKey ?? UNKNOWN_ISSUE_KEY,
    known: Boolean(rule)
  };
  if (!rule) return base;
  if (rule.target === 'node') {
    return { ...base, nodeKey: detail || null };
  }
  if (rule.target === 'edge') {
    const endpoints = parseEdgeDetail(detail);
    return { ...base, edgeKey: endpoints ? edgeId(endpoints.from, endpoints.to) : null };
  }
  return base;
}

/** 把一组错误码归集成画布高亮用的集合。 */
export function collectValidationTargets(errors: string[]): StudioValidationTargets {
  const nodeKeys = new Set<string>();
  const edgeKeys = new Set<string>();
  let globalCount = 0;
  for (const raw of errors ?? []) {
    const issue = parseValidationIssue(raw);
    if (issue.nodeKey) nodeKeys.add(issue.nodeKey);
    else if (issue.edgeKey) edgeKeys.add(issue.edgeKey);
    else globalCount += 1;
  }
  return { nodeKeys, edgeKeys, globalCount };
}

/** 渲染一条问题；翻译函数由调用方注入，便于在非 React 场景（单测）里直接验证映射。 */
export function describeIssue(
  issue: StudioValidationIssue,
  t: (key: string, params?: Record<string, unknown>) => string
): string {
  if (!issue.known) return t(UNKNOWN_ISSUE_KEY, { code: issue.raw });
  const params: Record<string, unknown> = {};
  if (issue.nodeKey) params.node = issue.nodeKey;
  if (issue.edgeKey) {
    const [from, to] = issue.edgeKey.split(':');
    params.from = from;
    params.to = to;
  }
  // 节点/边码已经把明细落在具体标识上；只有整图码需要把明细原文交给文案。
  if (!issue.nodeKey && !issue.edgeKey && issue.detail) params.detail = issue.detail;
  return t(issue.messageKey, params);
}

/**
 * 启动等写接口返回的错误：服务端把稳定码写在消息前缀（如 `GLOB_NOT_SUPPORTED：…`）。
 *
 * <p>命中已知码时用本地化文案并保留服务端原文作为明细；未命中时原样展示服务端消息，不吞掉信息。
 */
export function describeServerError(
  message: string,
  t: (key: string, params?: Record<string, unknown>) => string
): string {
  const text = String(message ?? '');
  const { code, detail } = splitIssueCode(text);
  const rule = CODE_RULES[code];
  if (!rule) return text;
  return t(rule.messageKey, { detail, node: detail });
}
