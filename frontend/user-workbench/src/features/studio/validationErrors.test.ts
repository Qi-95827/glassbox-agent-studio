import { describe, expect, it } from 'vitest';
import {
  collectValidationTargets,
  describeIssue,
  describeServerError,
  parseValidationIssue,
  splitIssueCode
} from './validationErrors';

/** 极简翻译桩：只为断言「用的是哪个键、带了什么参数」。 */
function makeT() {
  const calls: Array<{ key: string; params?: Record<string, unknown> }> = [];
  const t = (key: string, params?: Record<string, unknown>) => {
    calls.push({ key, params });
    return `${key}|${JSON.stringify(params ?? {})}`;
  };
  return { t, calls };
}

describe('蓝图校验错误码解析', () => {
  it('拆出稳定码与明细，节点码指向对应节点', () => {
    const issue = parseValidationIssue('NODE_WRITE_REQUIRES_INDEPENDENT_REVIEW:writer-1');
    expect(issue.code).toBe('NODE_WRITE_REQUIRES_INDEPENDENT_REVIEW');
    expect(issue.target).toBe('node');
    expect(issue.nodeKey).toBe('writer-1');
    expect(issue.edgeKey).toBeNull();
    expect(issue.known).toBe(true);
    expect(issue.messageKey).toBe('studio.validation.NODE_WRITE_REQUIRES_INDEPENDENT_REVIEW');
  });

  it('边码按 from->to 归一成画布边标识', () => {
    const issue = parseValidationIssue('EDGE_UNKNOWN_NODE:a-1->b-2');
    expect(issue.target).toBe('edge');
    expect(issue.edgeKey).toBe('a-1:b-2');
    expect(issue.nodeKey).toBeNull();
  });

  it('整图码不带节点或边，避免把明细误标成节点', () => {
    const issue = parseValidationIssue('GRAPH_HAS_CYCLE');
    expect(issue.target).toBe('global');
    expect(issue.nodeKey).toBeNull();
    expect(issue.edgeKey).toBeNull();
  });

  it('纯文本写入与自环各自命中正确的定位目标', () => {
    expect(parseValidationIssue('TEXT_ONLY_CANNOT_WRITE:w1').nodeKey).toBe('w1');
    expect(parseValidationIssue('EDGE_SELF_LOOP:w1').nodeKey).toBe('w1');
    expect(parseValidationIssue('EDGE_DUPLICATE:a->b').edgeKey).toBe('a:b');
  });

  it('未知错误码保留原文，不静默丢弃', () => {
    const issue = parseValidationIssue('SOME_FUTURE_RULE:detail');
    expect(issue.known).toBe(false);
    expect(issue.messageKey).toBe('studio.validation.UNKNOWN');
    expect(issue.raw).toBe('SOME_FUTURE_RULE:detail');
    const { t } = makeT();
    expect(describeIssue(issue, t)).toContain('SOME_FUTURE_RULE:detail');
  });

  it('校验通过时的断点归一提示是已知警告，不是未知错误', () => {
    const warning = parseValidationIssue('BREAKPOINT_NORMALIZED_TO_RECEIVER');
    expect(warning.known).toBe(true);
    expect(warning.messageKey).toBe('studio.validation.BREAKPOINT_NORMALIZED_TO_RECEIVER');
    expect(warning.target).toBe('global');
  });

  it('只按第一个冒号切分，明细里的冒号不会被吃掉', () => {
    expect(splitIssueCode('GLOB_NOT_SUPPORTED:src/**: 通配符')).toEqual({
      code: 'GLOB_NOT_SUPPORTED',
      detail: 'src/**: 通配符'
    });
  });
});

describe('校验错误码 → 文案映射', () => {
  it('已知码用具体文案键，并带上节点/边参数', () => {
    const { t, calls } = makeT();
    const issue = parseValidationIssue('NODE_KEY_DUPLICATE:dup-1');
    describeIssue(issue, t);
    expect(calls[0].key).toBe('studio.validation.NODE_KEY_DUPLICATE');
    expect(calls[0].params).toEqual({ node: 'dup-1' });

    calls.length = 0;
    describeIssue(parseValidationIssue('EDGE_DUPLICATE:x-1->y-2'), t);
    expect(calls[0].params).toMatchObject({ from: 'x-1', to: 'y-2' });
  });

  it('启动阶段的 GLOB_NOT_SUPPORTED 也走本地化，并保留服务端明细', () => {
    const { t, calls } = makeT();
    const text = describeServerError('GLOB_NOT_SUPPORTED：writer 的写入模式含通配符', t);
    expect(text).toContain('studio.validation.GLOB_NOT_SUPPORTED');
    expect(calls[0].params).toMatchObject({ detail: 'writer 的写入模式含通配符' });
  });

  it('未识别的服务端消息原样返回，不吞信息', () => {
    const { t } = makeT();
    expect(describeServerError('工作区不存在或无权访问。', t)).toBe('工作区不存在或无权访问。');
  });
});

describe('校验目标归集', () => {
  it('分别收集节点、边与整图问题数量', () => {
    const targets = collectValidationTargets([
      'NODE_WRITE_REQUIRES_INDEPENDENT_REVIEW:writer-1',
      'TEXT_ONLY_CANNOT_WRITE:writer-1',
      'EDGE_UNKNOWN_NODE:a->b',
      'GRAPH_HAS_CYCLE',
      'NAME_INVALID'
    ]);
    expect([...targets.nodeKeys]).toEqual(['writer-1']);
    expect([...targets.edgeKeys]).toEqual(['a:b']);
    expect(targets.globalCount).toBe(2);
  });

  it('空输入不产生任何标红目标', () => {
    const targets = collectValidationTargets([]);
    expect(targets.nodeKeys.size).toBe(0);
    expect(targets.edgeKeys.size).toBe(0);
    expect(targets.globalCount).toBe(0);
  });
});
