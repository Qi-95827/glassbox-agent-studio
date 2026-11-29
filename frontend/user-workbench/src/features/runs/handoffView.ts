/**
 * 运行交接透视三列的读取与降级文案。
 *
 * <p>三列 `values` 的键随接收类型变化（Agent 尝试 vs 系统检查），因此这里只用安全读取函数，
 * 不做类型断言、不假设某个键一定存在。降级状态一律按服务端给出的枚举名映射，不本地推测。
 */

import type { JsonObject } from '../../types/workbench';
import type { HandoffEdgeColumn, HandoffEdgeOccurrence } from '../../types/studio';
import { shortId } from '../../utils/format';

/** 三列中单行的展示结构。 */
export interface HandoffValueLine {
  key: string;
  /** 展示用标签：已知键本地化，未知键回退到线上键名。 */
  label: string;
  text: string;
  /** 是否为「不适用」占位（系统检查接收）。 */
  notApplicable: boolean;
}

/** 轮次选择键：`receiverKind + receiverId` 才能唯一确定一轮。 */
export function occurrenceKey(occurrence: HandoffEdgeOccurrence | null | undefined): string {
  if (!occurrence) return '';
  return `${occurrence.receiverKind}:${occurrence.receiverId}`;
}

/** 轮次按钮文案。 */
export function occurrenceLabel(
  occurrence: HandoffEdgeOccurrence,
  t: (key: string, params?: Record<string, unknown>) => string
): string {
  const kindKey = `handoff.receiver.${String(occurrence.receiverKind).toUpperCase()}`;
  const kind = t(kindKey);
  const kindLabel = kind === kindKey ? String(occurrence.receiverKind) : kind;
  return t('handoff.occurrence.label', {
    kind: kindLabel,
    id: shortId(occurrence.receiverId),
    attempt: occurrence.receiverAttemptNo ?? '—'
  });
}

/** 安全读字符串。 */
export function readString(values: JsonObject | null | undefined, key: string): string | null {
  const value = values?.[key];
  if (typeof value === 'string') return value;
  if (typeof value === 'number' || typeof value === 'boolean') return String(value);
  return null;
}

/** 安全读数字。 */
export function readNumber(values: JsonObject | null | undefined, key: string): number | null {
  const value = values?.[key];
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

/** 安全读数组。 */
export function readArray(values: JsonObject | null | undefined, key: string): unknown[] {
  const value = values?.[key];
  return Array.isArray(value) ? value : [];
}

/** 任意 JSON 值的单行展示：对象/数组序列化，`null` 显示为占位。 */
export function formatHandoffValue(value: unknown): string {
  if (value === null || value === undefined) return '—';
  if (typeof value === 'string') return value;
  if (typeof value === 'number' || typeof value === 'boolean') return String(value);
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

/**
 * 列内的键是否应当以「不适用」呈现。
 *
 * <p>系统检查接收没有 Agent 尝试，服务端把模型/工具/Token 三项都标成 `NOT_APPLICABLE`；
 * 这里只按服务端返回值判断，绝不因为字段缺失就显示「不适用」。
 */
export function isNotApplicable(values: JsonObject | null | undefined, key: string): boolean {
  return readString(values, key) === 'NOT_APPLICABLE';
}

/** 接收归属的降级文案键；未记录的归因返回 `null`。 */
export function attributionNoticeKey(values: JsonObject | null | undefined): string | null {
  const attribution = readString(values, 'attribution');
  if (attribution === 'ACCEPTED_NO_MODEL_CALL') return 'handoff.attribution.ACCEPTED_NO_MODEL_CALL';
  if (attribution === 'LEGACY_ESTIMATE_ONLY') return 'handoff.attribution.LEGACY_ESTIMATE_ONLY';
  return null;
}

/** 载荷可用性文案键。 */
export function payloadAvailabilityKey(values: JsonObject | null | undefined): string | null {
  const status = readString(values, 'payloadAvailability');
  if (!status) return null;
  return `handoff.payload.${status}`;
}

/**
 * 三列中的已知键 → 本地化标签。
 *
 * <p>这里只做「展示名」，不做取值推断：键存在才渲染，未知键原样展示线上键名。
 */
const VALUE_LABEL_KEYS: Record<string, string> = {
  sourceRunId: 'handoff.value.sourceRunId',
  senderAttemptId: 'handoff.value.senderAttemptId',
  toolEvidenceCount: 'handoff.value.toolEvidenceCount',
  handoffChecks: 'handoff.value.handoffChecks',
  edgeContract: 'handoff.value.edgeContract',
  contractSha256: 'handoff.value.contractSha256',
  contractJson: 'handoff.value.contractJson',
  attribution: 'handoff.value.attribution',
  modelCallId: 'handoff.value.modelCallId',
  injectedChars: 'handoff.value.injectedChars',
  estimatedTokens: 'handoff.value.estimatedTokens',
  excerptPreview: 'handoff.value.excerptPreview',
  payloadAvailability: 'handoff.value.payloadAvailability',
  modelAttribution: 'handoff.value.modelAttribution',
  toolFunnel: 'handoff.value.toolFunnel',
  tokens: 'handoff.value.tokens',
  checkStatus: 'handoff.value.checkStatus',
  checkSummary: 'handoff.value.checkSummary',
  sourceKind: 'handoff.value.sourceKind',
  sourceAttemptId: 'handoff.value.sourceAttemptId',
  sourceCheckId: 'handoff.value.sourceCheckId'
};

/** 键的本地化标签键。 */
export function valueLabelKey(key: string): string {
  return VALUE_LABEL_KEYS[key] ?? '';
}

/** 翻译已知键；缺键时回退到线上原值，避免界面出现裸 i18n 键。 */
function translatedOr(
  value: string,
  key: string,
  t: (key: string, params?: Record<string, unknown>) => string
): string {
  const text = t(key);
  return text === key ? value : text;
}

/** 结构化键（数组/对象）的专用渲染。 */
function structuredText(key: string, value: unknown): string | null {
  if (key === 'handoffChecks') {
    const checks = Array.isArray(value) ? value : [];
    return checks
      .map(item => {
        const record = (item ?? {}) as JsonObject;
        const id = readString(record, 'checkId') ?? '—';
        const acceptedAt = readString(record, 'acceptedAt');
        return acceptedAt ? `${id} @ ${acceptedAt}` : id;
      })
      .join('\n');
  }
  if (key === 'edgeContract') {
    const record = (value ?? {}) as JsonObject;
    const digest = readString(record, 'contractSha256');
    const json = readString(record, 'contractJson');
    return [digest ? `sha256: ${digest}` : null, json ?? null].filter(Boolean).join('\n');
  }
  return null;
}

/**
 * 把一列 `values` 变成可渲染的行。
 *
 * <p>顺序沿用服务端 Map 的插入顺序：那是投影时的语义顺序（上游 → 闸门 → 接收），重新排序会读成另一回事。
 */
export function columnLines(
  column: HandoffEdgeColumn | null | undefined,
  t: (key: string, params?: Record<string, unknown>) => string
): HandoffValueLine[] {
  const values = column?.values;
  if (!values) return [];
  return Object.entries(values).map(([key, value]) => {
    const labelI18n = valueLabelKey(key);
    const label = labelI18n ? translatedOr(key, labelI18n, t) : key;
    const notApplicable = value === 'NOT_APPLICABLE';
    const structured = structuredText(key, value);
    let text: string;
    if (structured != null) {
      text = structured;
    } else if (notApplicable) {
      text = t('handoff.value.notApplicable');
    } else if (key === 'attribution' && typeof value === 'string') {
      text = translatedOr(value, `handoff.attribution.${value}`, t);
    } else if (key === 'payloadAvailability' && typeof value === 'string') {
      text = translatedOr(value, `handoff.payload.${value}`, t);
    } else {
      text = formatHandoffValue(value);
    }
    return { key, label, text, notApplicable };
  });
}

/** 列内备注：原样展示服务端字符串，不做任何改写。 */
export function columnNotes(column: HandoffEdgeColumn | null | undefined): string[] {
  return (column?.notes ?? []).filter(note => typeof note === 'string' && note.length > 0);
}

/**
 * 三列是否都为空。
 *
 * <p>用于区分「这一轮确实没有任何证据」与「还在加载」：为空时给出明确说明，而不是空白面板。
 */
export function isColumnEmpty(column: HandoffEdgeColumn | null | undefined): boolean {
  return Object.keys(column?.values ?? {}).length === 0;
}
