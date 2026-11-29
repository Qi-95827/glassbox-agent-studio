import { describe, expect, it } from 'vitest';
import {
  addHandoffEdge,
  addNode,
  canAddRevisionEdge,
  edgeId,
  emptyDraft,
  findEdge,
  findNode,
  linesToValues,
  nodeFromAsset,
  normalizeDraft,
  patchNode,
  removeEdge,
  removeNode,
  removeRevisionEdge,
  scopeLabel,
  semanticRoleForPermission,
  slugKey,
  STUDIO_KEY_PATTERN,
  STUDIO_MAX_NODES,
  STUDIO_MAX_REVISIONS,
  uniqueNodeKey,
  upsertRevisionEdge,
  valuesToLines
} from './studioDraft';
import type { StudioDraft, StudioNode } from '../../types/studio';

const privateAsset = {
  kind: 'private-agent' as const,
  id: 'agent-1',
  name: 'Review Agent',
  version: 3,
  permissionRole: 'REVIEWER'
};

function node(key: string, patch: Partial<StudioNode> = {}): StudioNode {
  return {
    key,
    label: key,
    semanticRole: 'WORKER',
    agentKind: 'private',
    definitionId: 'agent-1',
    definitionVersion: 1,
    readPatterns: [],
    writePatterns: [],
    outputs: [],
    budget: null,
    modelOverride: null,
    breakpointBefore: false,
    posX: 0,
    posY: 0,
    ...patch
  };
}

function draftWith(nodes: StudioNode[], edges: StudioDraft['edges'] = []): StudioDraft {
  return { ...emptyDraft(), name: 'd', nodes, edges };
}

describe('节点标识', () => {
  it('只保留合法字符，并折叠成连字符', () => {
    expect(slugKey('Review Agent!')).toBe('review-agent');
    expect(slugKey('  中文  ')).toBe('node');
    expect(STUDIO_KEY_PATTERN.test(slugKey('A_B 1'))).toBe(true);
  });

  it('重名时追加序号且仍不超长', () => {
    const key = uniqueNodeKey('coder', ['coder']);
    expect(key).toBe('coder-2');
    const longBase = 'a'.repeat(64);
    const longKey = uniqueNodeKey(longBase, [longBase]);
    expect(longKey.length).toBeLessThanOrEqual(64);
    expect(STUDIO_KEY_PATTERN.test(longKey)).toBe(true);
  });

  it('私有 Agent 落成固定版本的 private 节点，并继承角色语义', () => {
    const created = nodeFromAsset(privateAsset, { x: 12.4, y: 30.6 }, ['review-agent']);
    expect(created.key).toBe('review-agent-2');
    expect(created.agentKind).toBe('private');
    expect(created.definitionId).toBe('agent-1');
    expect(created.definitionVersion).toBe(3);
    expect(created.semanticRole).toBe('REVIEWER');
    expect(created.posX).toBe(12);
    expect(created.posY).toBe(31);
    expect(created.budget).toBeNull();
    expect(semanticRoleForPermission('ANALYST')).toBe('WORKER');
  });

  it('内置角色节点用 builtin:<kind> 作为定义引用，标识回退到角色名', () => {
    const created = nodeFromAsset(
      {
        kind: 'builtin-role',
        id: 'reviewer',
        name: '审查',
        version: 1,
        permissionRole: ''
      },
      { x: 0, y: 0 },
      []
    );
    expect(created.agentKind).toBe('reviewer');
    expect(created.definitionId).toBe('builtin:reviewer');
    expect(created.semanticRole).toBe('REVIEWER');
    // 中文名经 slugKey 只会得到 `node`；此时必须退回角色名，避免整图都是 node / node-2。
    expect(created.key).toBe('reviewer');
  });

  it('中文 Agent 名退回稳定 ID 作为标识', () => {
    const created = nodeFromAsset(
      {
        kind: 'private-agent',
        id: 'a1b2c3d4-0000',
        name: '代码审查助手',
        version: 2,
        permissionRole: 'REVIEWER'
      },
      { x: 0, y: 0 },
      []
    );
    expect(created.key).toBe('a1b2c3d4-0000');
    expect(STUDIO_KEY_PATTERN.test(created.key)).toBe(true);
  });
});

describe('草稿增删改', () => {
  it('节点超过上限后不再追加', () => {
    let draft = emptyDraft();
    for (let index = 0; index < STUDIO_MAX_NODES; index += 1) {
      draft = addNode(draft, node(`n-${index}`));
    }
    expect(draft.nodes).toHaveLength(STUDIO_MAX_NODES);
    const blocked = addNode(draft, node('n-extra'));
    expect(blocked.nodes).toHaveLength(STUDIO_MAX_NODES);
  });

  it('删除节点会同步清掉指向它的边与回边', () => {
    const draft = {
      ...draftWith(
        [node('a'), node('b')],
        [
          { from: 'a', to: 'b', handoffContract: null, breakpointOnHandoff: false },
          { from: 'b', to: 'a', handoffContract: null, breakpointOnHandoff: false }
        ]
      ),
      revisionEdges: [{ reviewer: 'b', target: 'a', maxRevisions: 1 }]
    };
    const next = removeNode(draft, 'a');
    expect(next.nodes.map(item => item.key)).toEqual(['b']);
    expect(next.edges).toHaveLength(0);
    expect(next.revisionEdges).toHaveLength(0);
  });

  it('拒绝自环、重复边与未知端点', () => {
    const draft = draftWith([node('a'), node('b')]);
    const selfLoop = addHandoffEdge(draft, 'a', 'a');
    expect(selfLoop.added).toBe(false);
    const unknown = addHandoffEdge(draft, 'a', 'zzz');
    expect(unknown.added).toBe(false);
    const once = addHandoffEdge(draft, 'a', 'b');
    expect(once.added).toBe(true);
    expect(findEdge(once.draft, edgeId('a', 'b'))).toEqual({
      from: 'a',
      to: 'b',
      handoffContract: null,
      breakpointOnHandoff: false
    });
    expect(addHandoffEdge(once.draft, 'a', 'b').added).toBe(false);
  });

  it('删除边会连带删除依赖它的反思回边', () => {
    const draft = {
      ...draftWith(
        [node('review', { agentKind: 'reviewer' }), node('writer', { agentKind: 'coder' })],
        [
          {
            from: 'review',
            to: 'writer',
            handoffContract: null,
            breakpointOnHandoff: false
          }
        ]
      ),
      revisionEdges: [{ reviewer: 'review', target: 'writer', maxRevisions: 2 }]
    };
    const next = removeEdge(draft, edgeId('review', 'writer'));
    expect(next.edges).toHaveLength(0);
    expect(next.revisionEdges).toHaveLength(0);
  });

  it('局部更新节点不影响其它节点', () => {
    const draft = draftWith([node('a'), node('b')]);
    const next = patchNode(draft, 'a', { label: '新标签', writePatterns: ['src/a.ts'] });
    expect(findNode(next, 'a')?.label).toBe('新标签');
    expect(findNode(next, 'a')?.writePatterns).toEqual(['src/a.ts']);
    expect(findNode(next, 'b')?.label).toBe('b');
  });
});

describe('反思回边规则', () => {
  const base = draftWith(
    [node('review', { agentKind: 'reviewer' }), node('writer', { agentKind: 'coder' })],
    [{ from: 'review', to: 'writer', handoffContract: null, breakpointOnHandoff: false }]
  );

  it('只有「审查节点 → 可写节点」的直接边允许回边', () => {
    expect(canAddRevisionEdge(base, 'review', 'writer')).toBe(true);
    expect(canAddRevisionEdge(base, 'writer', 'review')).toBe(false);
    const noEdge = draftWith([node('review', { agentKind: 'reviewer' }), node('writer')]);
    expect(canAddRevisionEdge(noEdge, 'review', 'writer')).toBe(false);
  });

  it('同一审查节点只保留一条回边，次数收敛到 1..3', () => {
    let draft = upsertRevisionEdge(base, 'review', 'writer', 9);
    expect(draft.revisionEdges).toEqual([
      { reviewer: 'review', target: 'writer', maxRevisions: STUDIO_MAX_REVISIONS }
    ]);
    draft = upsertRevisionEdge(draft, 'review', 'writer', 0);
    expect(draft.revisionEdges[0].maxRevisions).toBe(1);
    draft = removeRevisionEdge(draft, 'review');
    expect(draft.revisionEdges).toHaveLength(0);
  });
});

describe('文本与标签工具', () => {
  it('多行输入去掉空行并支持逗号分隔', () => {
    expect(linesToValues('src/a.ts\n\n src/b.ts , c.ts ')).toEqual([
      'src/a.ts',
      'src/b.ts',
      'c.ts'
    ]);
    expect(valuesToLines(['a', 'b'])).toBe('a\nb');
    expect(valuesToLines(null)).toBe('');
  });

  it('缺键时授权范围回退到线上枚举名', () => {
    const t = (key: string) => key;
    expect(scopeLabel('WORKSPACE_READ_ONLY', t)).toBe('WORKSPACE_READ_ONLY');
    expect(
      scopeLabel('TEXT_ONLY', (key: string) => (key.endsWith('TEXT_ONLY') ? '纯文本' : key))
    ).toBe('纯文本');
  });

  it('服务端草稿缺集合字段时补齐成可编辑形状', () => {
    const normalized = normalizeDraft({
      name: 'x',
      description: null,
      requiredScope: 'TEXT_ONLY',
      maxAttempts: null,
      nodes: [{ key: 'a', label: 'A' } as unknown as StudioNode],
      edges: null as unknown as StudioDraft['edges'],
      revisionEdges: null as unknown as StudioDraft['revisionEdges']
    });
    expect(normalized.maxAttempts).toBe(1);
    expect(normalized.edges).toEqual([]);
    expect(normalized.revisionEdges).toEqual([]);
    expect(normalized.nodes[0].readPatterns).toEqual([]);
    expect(normalized.nodes[0].posX).toBe(0);
  });
});
