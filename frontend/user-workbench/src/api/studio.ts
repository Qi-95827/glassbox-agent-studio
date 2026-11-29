import { get as clientGet, post as clientPost, put as clientPut } from './client';
import type {
  BlueprintLaunchPayload,
  BlueprintLaunchView,
  BlueprintUpdatePayload,
  BlueprintValidationResult,
  BlueprintVersionView,
  BlueprintView,
  PrivateAgentView,
  PrivateFunnelPreview,
  PrivateFunnelPreviewPayload,
  PrivateRecipe,
  PrivateRotateSecretPayload,
  PrivateSkillView,
  PrivateToolView,
  StudioDraft
} from '../types/studio';

/**
 * V7 只读/写请求可选项：与 `client.js` 的 `request(path, options)` 一致。
 *
 * <p>目前只用到 `signal`（切换蓝图时取消旧的校验请求）。
 */
export interface StudioRequestOptions {
  signal?: AbortSignal;
}

/** `client.js` 的 GET：已确认下发 `{ ...options, method: 'GET' }`。 */
type GetRequest = <T>(path: string, options?: StudioRequestOptions) => Promise<T>;

/** `client.js` 的写请求：`data` 会被序列化成 JSON body。 */
type MutateRequest = <T>(
  path: string,
  data?: unknown,
  options?: StudioRequestOptions
) => Promise<T>;

// `client.js` 仍是 JS：它能推出来的返回类型只有 `any`。在这个唯一边界上一次性声明成显式泛型签名。
const get = clientGet as GetRequest;
const post = clientPost as MutateRequest;
const put = clientPut as MutateRequest;

/**
 * 三栏工作室接口。
 *
 * <p>保存/更新/发布都携带 `expectedDraftSha256`：服务端用「草稿摘要仍等于期望值」做乐观并发控制，
 * 摘要过期返回 409，前端必须提示刷新而不是静默覆盖。
 */
export const studioApi = {
  blueprints: (options?: StudioRequestOptions): Promise<BlueprintView[]> =>
    get('/studio/blueprints', options),
  blueprint: (id: string, options?: StudioRequestOptions): Promise<BlueprintView> =>
    get(`/studio/blueprints/${encodeURIComponent(id)}`, options),
  create: (draft: StudioDraft): Promise<BlueprintView> => post('/studio/blueprints', draft),
  update: (id: string, expectedDraftSha256: string, draft: StudioDraft): Promise<BlueprintView> => {
    const payload: BlueprintUpdatePayload = { expectedDraftSha256, draft };
    return put(`/studio/blueprints/${encodeURIComponent(id)}`, payload);
  },
  /** 只读校验：无副作用，可被画布按输入防抖调用。 */
  validate: (
    draft: StudioDraft,
    options?: StudioRequestOptions
  ): Promise<BlueprintValidationResult> => post('/studio/blueprints/validate', draft, options),
  publish: (id: string, expectedDraftSha256: string): Promise<BlueprintVersionView> =>
    post(`/studio/blueprints/${encodeURIComponent(id)}/publish`, { expectedDraftSha256 }),
  archive: (id: string): Promise<BlueprintView> =>
    post(`/studio/blueprints/${encodeURIComponent(id)}/archive`),
  versions: (id: string, options?: StudioRequestOptions): Promise<BlueprintVersionView[]> =>
    get(`/studio/blueprints/${encodeURIComponent(id)}/versions`, options),
  version: (id: string, version: number): Promise<BlueprintVersionView> =>
    get(`/studio/blueprints/${encodeURIComponent(id)}/versions/${version}`),
  launch: (
    id: string,
    version: number,
    payload: BlueprintLaunchPayload
  ): Promise<BlueprintLaunchView> =>
    post(`/studio/blueprints/${encodeURIComponent(id)}/versions/${version}/launch`, payload)
};

/**
 * 「我的」资产读取与 V7 增量接口。
 *
 * <p>新建/更新仍走既有 `api/agents.js`（与旧编辑器共用同一套保存语义），这里只补 V7 新增的只读与凭据接口，
 * 避免两份保存路径各自演化。
 */
export const privateStudioApi = {
  agents: (options?: StudioRequestOptions): Promise<PrivateAgentView[]> =>
    get('/my/agents', options),
  tools: (options?: StudioRequestOptions): Promise<PrivateToolView[]> => get('/my/tools', options),
  skills: (options?: StudioRequestOptions): Promise<PrivateSkillView[]> =>
    get('/my/skills', options),
  /** 同源权限漏斗预览：服务端不写库、不注册工具、不解密凭据。 */
  previewFunnel: (payload: PrivateFunnelPreviewPayload): Promise<PrivateFunnelPreview> =>
    post('/my/agents/preview-funnel', payload),
  /** 无密钥配方（JSON）：字段与固定版本快照一致，不含任何凭据。 */
  recipe: (id: string, version: number): Promise<PrivateRecipe> =>
    get(`/my/agents/${encodeURIComponent(id)}/versions/${version}/recipe?format=json`),
  /** 配方 Markdown 下载地址：由服务端渲染成 `text/markdown` 纯文本。 */
  recipeUrl: (id: string, version: number, format: 'json' | 'md' = 'md'): string =>
    `/api/my/agents/${encodeURIComponent(id)}/versions/${version}/recipe?format=${format}`,
  /** 轮换凭据：只提交明文一次，响应只回掩码摘要与新版本号。 */
  rotateToolSecret: (id: string, payload: PrivateRotateSecretPayload): Promise<PrivateToolView> =>
    post(`/my/tools/${encodeURIComponent(id)}/rotate-secret`, payload)
};
