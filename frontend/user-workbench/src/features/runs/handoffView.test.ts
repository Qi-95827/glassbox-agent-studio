import { describe, expect, it } from 'vitest';
import type { HandoffEdgeOccurrence } from '../../types/studio';
import {
  attributionNoticeKey,
  columnLines,
  columnNotes,
  formatHandoffValue,
  isColumnEmpty,
  isNotApplicable,
  occurrenceKey,
  occurrenceLabel,
  payloadAvailabilityKey,
  readArray,
  readNumber,
  readString
} from './handoffView';

/**
 * 翻译桩：真实 `t` 对存在的键返回译文，而这里返回 `T[键]` 前缀。
 *
 * <p>刻意不用「原样返回键」：读取层在缺键时会回退到线上枚举名，如果桩也返回键名就分不清
 * 「命中翻译」与「走了回退」两种情况。
 */
const t = (key: string, params?: Record<string, unknown>) =>
  params ? `T[${key}]|${JSON.stringify(params)}` : `T[${key}]`;

describe('交接列的安全读取', () => {
  it('只接受真实类型，不做隐式转换', () => {
    const values = { name: 'x', count: 3, flag: true, list: [1], nil: null };
    expect(readString(values, 'name')).toBe('x');
    expect(readString(values, 'count')).toBe('3');
    expect(readString(values, 'nil')).toBeNull();
    expect(readNumber(values, 'count')).toBe(3);
    expect(readNumber(values, 'name')).toBeNull();
    expect(readArray(values, 'list')).toEqual([1]);
    expect(readArray(values, 'name')).toEqual([]);
    expect(readString(null, 'x')).toBeNull();
  });

  it('任意 JSON 值都能单行展示，null 显示占位', () => {
    expect(formatHandoffValue(null)).toBe('—');
    expect(formatHandoffValue('a')).toBe('a');
    expect(formatHandoffValue(3)).toBe('3');
    expect(formatHandoffValue({ a: 1 })).toBe('{"a":1}');
  });

  it('只有服务端明确的 NOT_APPLICABLE 才算不适用', () => {
    expect(isNotApplicable({ modelAttribution: 'NOT_APPLICABLE' }, 'modelAttribution')).toBe(true);
    expect(isNotApplicable({}, 'modelAttribution')).toBe(false);
    expect(isNotApplicable({ modelAttribution: 'LEGACY_ESTIMATE_ONLY' }, 'modelAttribution')).toBe(
      false
    );
  });
});

describe('降级状态映射', () => {
  it('归因枚举映射到具体文案键，未知值不猜', () => {
    expect(attributionNoticeKey({ attribution: 'ACCEPTED_NO_MODEL_CALL' })).toBe(
      'handoff.attribution.ACCEPTED_NO_MODEL_CALL'
    );
    expect(attributionNoticeKey({ attribution: 'LEGACY_ESTIMATE_ONLY' })).toBe(
      'handoff.attribution.LEGACY_ESTIMATE_ONLY'
    );
    expect(attributionNoticeKey({ attribution: 'SOMETHING_NEW' })).toBeNull();
    expect(attributionNoticeKey({})).toBeNull();
  });

  it('载荷可用性映射到四种线上状态', () => {
    expect(payloadAvailabilityKey({ payloadAvailability: 'AVAILABLE' })).toBe(
      'handoff.payload.AVAILABLE'
    );
    expect(payloadAvailabilityKey({ payloadAvailability: 'PAYLOAD_PURGED' })).toBe(
      'handoff.payload.PAYLOAD_PURGED'
    );
    expect(payloadAvailabilityKey({ payloadAvailability: 'UNAVAILABLE' })).toBe(
      'handoff.payload.UNAVAILABLE'
    );
    expect(payloadAvailabilityKey({ payloadAvailability: 'NOT_APPLICABLE' })).toBe(
      'handoff.payload.NOT_APPLICABLE'
    );
    expect(payloadAvailabilityKey({})).toBeNull();
  });
});

describe('列渲染', () => {
  it('保留服务端插入顺序，未知键回退到线上键名', () => {
    const lines = columnLines(
      {
        values: { sourceRunId: 'run-1', mysteryKey: 'v' },
        notes: []
      },
      t
    );
    expect(lines.map(line => line.key)).toEqual(['sourceRunId', 'mysteryKey']);
    expect(lines[0].label).toBe('T[handoff.value.sourceRunId]');
    expect(lines[0].text).toBe('run-1');
    expect(lines[1].label).toBe('mysteryKey');
    expect(lines[1].text).toBe('v');
  });

  it('归因列展示本地化文案，而不是原始枚举', () => {
    const [line] = columnLines({ values: { attribution: 'ACCEPTED_NO_MODEL_CALL' }, notes: [] }, t);
    expect(line.text).toBe('T[handoff.attribution.ACCEPTED_NO_MODEL_CALL]');
  });

  it('载荷可用性列同样本地化，未知状态回退到原值', () => {
    const [purged] = columnLines(
      { values: { payloadAvailability: 'PAYLOAD_PURGED' }, notes: [] },
      t
    );
    expect(purged.text).toBe('T[handoff.payload.PAYLOAD_PURGED]');
    // 缺键时真实 t 会原样返回键名；读取层必须回退到线上原值，而不是把键名显示出来。
    const missingKey = (key: string) => key;
    const [future] = columnLines(
      { values: { payloadAvailability: 'FUTURE_STATE' }, notes: [] },
      missingKey
    );
    expect(future.text).toBe('FUTURE_STATE');
  });

  it('结构化键展开成可读文本', () => {
    const [checks] = columnLines(
      {
        values: { handoffChecks: [{ checkId: 'c1', acceptedAt: '2026-01-01T00:00:00Z' }] },
        notes: []
      },
      t
    );
    expect(checks.text).toBe('c1 @ 2026-01-01T00:00:00Z');

    const [contract] = columnLines(
      {
        values: { edgeContract: { contractSha256: 'abc', contractJson: '{"a":1}' } },
        notes: []
      },
      t
    );
    expect(contract.text).toContain('sha256: abc');
    expect(contract.text).toContain('{"a":1}');
  });

  it('备注原样保留，空列可判定', () => {
    expect(columnNotes({ values: {}, notes: ['note-1', ''] })).toEqual(['note-1']);
    expect(isColumnEmpty({ values: {}, notes: [] })).toBe(true);
    expect(isColumnEmpty({ values: { a: 1 }, notes: [] })).toBe(false);
  });
});

describe('轮次标识', () => {
  const occurrence = (
    patch: Partial<HandoffEdgeOccurrence> &
      Pick<HandoffEdgeOccurrence, 'receiverKind' | 'receiverId'>
  ): HandoffEdgeOccurrence => ({
    receiverAttemptNo: 1,
    sourceKind: 'AGENT',
    sourceRunId: 'run-1',
    acceptedAt: null,
    ...patch
  });

  it('receiverKind 与 receiverId 共同构成唯一键', () => {
    expect(occurrenceKey(occurrence({ receiverKind: 'AGENT', receiverId: 'a-1' }))).toBe(
      'AGENT:a-1'
    );
    expect(occurrenceKey(null)).toBe('');
  });

  it('轮次文案包含接收类型、短标识与尝试序号', () => {
    const label = occurrenceLabel(
      occurrence({
        receiverKind: 'SYSTEM_CHECK',
        receiverId: 'check-123456789',
        receiverAttemptNo: 2
      }),
      t
    );
    expect(label).toContain('T[handoff.occurrence.label]');
    expect(label).toContain('T[handoff.receiver.SYSTEM_CHECK]');
    expect(label).toContain('check-12');
    expect(label).toContain('2');
  });
});
