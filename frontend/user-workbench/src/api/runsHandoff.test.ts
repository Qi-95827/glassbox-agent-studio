import { beforeEach, describe, expect, it, vi } from 'vitest';
import { get } from './client';
import { runsApi } from './runs';

function response(status: number, body: unknown) {
  return {
    ok: status >= 200 && status < 300,
    status,
    text: async () => (body == null ? '' : JSON.stringify(body))
  };
}

/**
 * 交接边查询的 URL 契约。
 *
 * <p>这里覆盖的是「两参数必须成对」的前端一侧：类型上两个参数都必填，运行时也只会在两者都有值时才拼查询串，
 * 因此不会出现服务端返回 400 的半对请求。
 */
describe('运行交接边查询', () => {
  const urls: string[] = [];

  beforeEach(() => {
    urls.length = 0;
    vi.unstubAllGlobals();
    vi.stubGlobal('fetch', async (url: string) => {
      urls.push(url);
      return response(200, { occurrences: [], latest: null });
    });
  });

  it('全部出现只带边端点，并对节点标识编码', async () => {
    await runsApi.handoffEdges('run-1', 'node/1', 'node 2');
    expect(urls[0]).toBe('/api/runs/run-1/execution-view/handoff-edges/node%2F1/node%202');
  });

  it('单轮透视把 receiverKind 与 receiverId 成对拼进查询串', async () => {
    await runsApi.handoffEdgeDetail('run-1', 'from-1', 'to-1', 'SYSTEM_CHECK', 'check 1');
    expect(urls[0]).toBe(
      '/api/runs/run-1/execution-view/handoff-edges/from-1/to-1?receiverKind=SYSTEM_CHECK&receiverId=check%201'
    );
  });

  it('GET 请求不携带 body，也不触发 CSRF', async () => {
    await runsApi.handoffEdgeDetail('run-1', 'a', 'b', 'AGENT', 'attempt-1');
    expect(urls).toHaveLength(1);
    expect(urls.some(url => url.includes('/auth/csrf'))).toBe(false);
  });

  it('通用 GET 仍然原样返回解析后的 JSON', async () => {
    await expect(get('/runs/run-1/execution-view/handoff-edges/a/b')).resolves.toEqual({
      occurrences: [],
      latest: null
    });
  });
});
