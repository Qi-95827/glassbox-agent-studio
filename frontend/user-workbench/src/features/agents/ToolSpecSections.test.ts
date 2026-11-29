import { describe, expect, it } from 'vitest';
import { mcpRefKey } from './AgentSpecSections';
import { DEFAULT_HTTP_CONFIG, parseHttpConfig, serializeHttpConfig } from './ToolSpecSections';

describe('受控 HTTP 冻结配置', () => {
  it('缺省或损坏的 configJson 回落到默认值，不把坏配置再提交一次', () => {
    expect(parseHttpConfig(null)).toEqual(DEFAULT_HTTP_CONFIG);
    expect(parseHttpConfig('{')).toEqual(DEFAULT_HTTP_CONFIG);
    expect(parseHttpConfig('null')).toEqual(DEFAULT_HTTP_CONFIG);
  });

  it('只接受 GET/POST/PUT，其余方法回落 GET', () => {
    expect(parseHttpConfig('{"method":"DELETE"}').method).toBe('GET');
    expect(parseHttpConfig('{"method":"put"}').method).toBe('PUT');
    expect(parseHttpConfig('{"method":"POST"}').method).toBe('POST');
  });

  it('序列化保留 origin、路径模板与上限，并去掉空白键', () => {
    const json = serializeHttpConfig({
      origin: ' https://api.example.com ',
      method: 'POST',
      pathTemplate: '/v1/x',
      allowedQueryKeys: ['q', ''],
      allowedPathPatterns: [],
      maxBytes: 2048,
      timeoutMs: 4000,
      maxResponseBytes: 8192
    });
    expect(JSON.parse(json)).toEqual({
      origin: 'https://api.example.com',
      method: 'POST',
      pathTemplate: '/v1/x',
      allowedQueryKeys: ['q'],
      allowedPathPatterns: [],
      maxBytes: 2048,
      timeoutMs: 4000,
      maxResponseBytes: 8192
    });
  });

  it('空路径模板归一为 /，保证服务端校验不会因空串失败', () => {
    const json = JSON.parse(serializeHttpConfig({ ...DEFAULT_HTTP_CONFIG, pathTemplate: '   ' }));
    expect(json.pathTemplate).toBe('/');
  });

  it('往返一次不丢字段', () => {
    const config = {
      ...DEFAULT_HTTP_CONFIG,
      origin: 'https://api.example.com',
      method: 'PUT' as const,
      allowedQueryKeys: ['a'],
      allowedPathPatterns: ['/data/*'],
      maxBytes: 512
    };
    expect(parseHttpConfig(serializeHttpConfig(config))).toEqual({
      ...config,
      origin: 'https://api.example.com',
      pathTemplate: '/',
      allowedPathPatterns: ['/data/*']
    });
  });
});

describe('MCP 引用唯一键', () => {
  it('服务器与工具名共同构成唯一键', () => {
    expect(
      mcpRefKey({
        serverId: 'server-1',
        serverSlug: 'demo',
        toolName: 'read_file',
        pinnedSchemaSha256: null,
        pinnedRiskLevel: 'LOW'
      })
    ).toBe('server-1::read_file');
  });
});
