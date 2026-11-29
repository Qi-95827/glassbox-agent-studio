import { beforeEach, describe, expect, it, vi } from 'vitest';
import { resetCsrfToken } from './client';
import { privateStudioApi, studioApi } from './studio';
import type { StudioDraft } from '../types/studio';

function response(status: number, body: unknown) {
  return {
    ok: status >= 200 && status < 300,
    status,
    text: async () => (body == null ? '' : JSON.stringify(body))
  };
}

interface Call {
  url: string;
  options: { method?: string; body?: string; headers?: Record<string, string> };
}

function stubFetch(reply: unknown = {}) {
  const calls: Call[] = [];
  const fetchMock = vi.fn(async (url: string, options: Call['options'] = {}) => {
    if (url === '/api/auth/csrf') return response(200, { token: 'csrf-1' });
    calls.push({ url, options });
    return response(200, reply);
  });
  vi.stubGlobal('fetch', fetchMock);
  return calls;
}

const draft: StudioDraft = {
  name: '交付检查',
  description: '先分析再实现',
  requiredScope: 'WORKSPACE_READ_ONLY',
  maxAttempts: 1,
  nodes: [
    {
      key: 'analyst-1',
      label: '分析',
      semanticRole: 'WORKER',
      agentKind: 'private',
      definitionId: 'agent-1',
      definitionVersion: 2,
      readPatterns: ['src/app.ts'],
      writePatterns: [],
      outputs: [],
      budget: null,
      modelOverride: null,
      breakpointBefore: false,
      posX: 10,
      posY: 20
    }
  ],
  edges: [],
  revisionEdges: []
};

describe('studioApi 请求形状', () => {
  beforeEach(() => {
    resetCsrfToken();
    vi.unstubAllGlobals();
  });

  it('列表与详情使用 /api/studio/blueprints 前缀', async () => {
    const calls = stubFetch([]);
    await studioApi.blueprints();
    await studioApi.blueprint('bp 1');
    expect(calls.map(call => call.url)).toEqual([
      '/api/studio/blueprints',
      '/api/studio/blueprints/bp%201'
    ]);
  });

  it('条件更新把 expectedDraftSha256 与 draft 一起提交', async () => {
    const calls = stubFetch({ id: 'bp-1' });
    await studioApi.update('bp-1', 'sha-1', draft);
    expect(calls).toHaveLength(1);
    expect(calls[0].url).toBe('/api/studio/blueprints/bp-1');
    expect(calls[0].options.method).toBe('PUT');
    expect(JSON.parse(calls[0].options.body as string)).toEqual({
      expectedDraftSha256: 'sha-1',
      draft
    });
  });

  it('校验是只读 POST，请求体就是草稿本身', async () => {
    const calls = stubFetch({ valid: true, draftSha256: 'sha-1', errors: [], warnings: [] });
    await studioApi.validate(draft);
    expect(calls[0].url).toBe('/api/studio/blueprints/validate');
    expect(calls[0].options.method).toBe('POST');
    expect(JSON.parse(calls[0].options.body as string)).toEqual(draft);
  });

  it('发布只提交期望摘要，归档是空 POST', async () => {
    const calls = stubFetch({ version: 1 });
    await studioApi.publish('bp-1', 'sha-1');
    await studioApi.archive('bp-1');
    expect(JSON.parse(calls[0].options.body as string)).toEqual({ expectedDraftSha256: 'sha-1' });
    expect(calls[1].url).toBe('/api/studio/blueprints/bp-1/archive');
    expect(calls[1].options.body).toBeUndefined();
  });

  it('启动固定到版本号，并原样提交幂等键与两类清单', async () => {
    const calls = stubFetch({ runId: 'run-1', replayed: false });
    await studioApi.launch('bp-1', 3, {
      workspaceId: 'ws-1',
      goal: '修好登录',
      modelMode: 'mock',
      modelConnectionId: null,
      clientRequestId: 'idem-1',
      constraints: ['不联网'],
      acceptanceCriteria: ['测试通过']
    });
    expect(calls[0].url).toBe('/api/studio/blueprints/bp-1/versions/3/launch');
    expect(JSON.parse(calls[0].options.body as string)).toMatchObject({
      workspaceId: 'ws-1',
      modelMode: 'mock',
      modelConnectionId: null,
      clientRequestId: 'idem-1',
      constraints: ['不联网'],
      acceptanceCriteria: ['测试通过']
    });
  });
});

describe('privateStudioApi v2 接口', () => {
  beforeEach(() => {
    resetCsrfToken();
    vi.unstubAllGlobals();
  });

  it('漏斗预览提交节点授权集合，不提交任何凭据', async () => {
    const calls = stubFetch({ granted: [], cropped: [], notes: [] });
    await privateStudioApi.previewFunnel({
      agentId: 'agent-1',
      version: 2,
      permissionRole: 'ANALYST',
      readPaths: ['src/app.ts'],
      writePaths: [],
      mcpToolNames: []
    });
    expect(calls[0].url).toBe('/api/my/agents/preview-funnel');
    expect(JSON.parse(calls[0].options.body as string)).toEqual({
      agentId: 'agent-1',
      version: 2,
      permissionRole: 'ANALYST',
      readPaths: ['src/app.ts'],
      writePaths: [],
      mcpToolNames: []
    });
  });

  it('配方 JSON 走 format=json，Markdown 给出可下载地址', async () => {
    const calls = stubFetch({ agentId: 'agent-1', version: 2 });
    await privateStudioApi.recipe('agent 1', 2);
    expect(calls[0].url).toBe('/api/my/agents/agent%201/versions/2/recipe?format=json');
    expect(privateStudioApi.recipeUrl('agent 1', 2)).toBe(
      '/api/my/agents/agent%201/versions/2/recipe?format=md'
    );
  });

  it('轮换凭据只提交明文与掩码摘要', async () => {
    const calls = stubFetch({ id: 'tool-1', secretVersion: 3 });
    await privateStudioApi.rotateToolSecret('tool-1', {
      secretJson: '{"token":"x"}',
      maskedSummary: 'tok…x'
    });
    expect(calls[0].url).toBe('/api/my/tools/tool-1/rotate-secret');
    expect(JSON.parse(calls[0].options.body as string)).toEqual({
      secretJson: '{"token":"x"}',
      maskedSummary: 'tok…x'
    });
  });
});
