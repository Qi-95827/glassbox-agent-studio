import {
  Alert,
  Box,
  Button,
  Chip,
  Divider,
  MenuItem,
  Stack,
  TextField,
  Typography
} from '@mui/material';
import KeyOutlined from '@mui/icons-material/KeyOutlined';
import { useI18n } from '../../i18n/I18nProvider';
import { googleTokens } from '../../theme/googleTheme';
import type { PrivateToolHttpConfig } from '../../types/studio';

/** 受控 HTTP 的默认上限；与服务端默认值一致，用户可改小不可绕过校验。 */
export const DEFAULT_HTTP_CONFIG: PrivateToolHttpConfig = {
  origin: '',
  method: 'GET',
  pathTemplate: '/',
  allowedQueryKeys: [],
  allowedPathPatterns: [],
  maxBytes: 1024,
  timeoutMs: 5000,
  maxResponseBytes: 4096
};

/** 把 `configJson` 解析成可编辑形状；损坏的 JSON 一律回落到默认值，绝不把坏配置再提交一次。 */
export function parseHttpConfig(configJson: string | null | undefined): PrivateToolHttpConfig {
  if (!configJson) return { ...DEFAULT_HTTP_CONFIG };
  try {
    const parsed = JSON.parse(configJson) as Partial<PrivateToolHttpConfig> | null;
    if (!parsed || typeof parsed !== 'object') return { ...DEFAULT_HTTP_CONFIG };
    const method = String(parsed.method ?? 'GET').toUpperCase();
    return {
      origin: typeof parsed.origin === 'string' ? parsed.origin : '',
      method: method === 'POST' || method === 'PUT' ? method : 'GET',
      pathTemplate: typeof parsed.pathTemplate === 'string' ? parsed.pathTemplate : '/',
      allowedQueryKeys: Array.isArray(parsed.allowedQueryKeys)
        ? parsed.allowedQueryKeys.map(String)
        : [],
      allowedPathPatterns: Array.isArray(parsed.allowedPathPatterns)
        ? parsed.allowedPathPatterns.map(String)
        : [],
      maxBytes: Number.isFinite(parsed.maxBytes) ? Number(parsed.maxBytes) : 1024,
      timeoutMs: Number.isFinite(parsed.timeoutMs) ? Number(parsed.timeoutMs) : 5000,
      maxResponseBytes: Number.isFinite(parsed.maxResponseBytes)
        ? Number(parsed.maxResponseBytes)
        : 4096
    };
  } catch {
    return { ...DEFAULT_HTTP_CONFIG };
  }
}

/** 序列化成 `ToolRequest.configJson`（后端要求是 JSON 字符串）。 */
export function serializeHttpConfig(config: PrivateToolHttpConfig): string {
  return JSON.stringify({
    origin: config.origin.trim(),
    method: config.method,
    pathTemplate: config.pathTemplate.trim() || '/',
    allowedQueryKeys: config.allowedQueryKeys.filter(Boolean),
    allowedPathPatterns: config.allowedPathPatterns.filter(Boolean),
    maxBytes: config.maxBytes,
    timeoutMs: config.timeoutMs,
    maxResponseBytes: config.maxResponseBytes
  });
}

/** 逗号分隔文本 ↔ 字符串数组。 */
function splitKeys(text: string): string[] {
  return String(text ?? '')
    .split(',')
    .map(item => item.trim())
    .filter(Boolean);
}

/** 工具编辑器中与 v2 有关的那部分表单。 */
export interface ToolSpecValue {
  executorKind: string;
  specProtocol: string;
  riskLevel: string;
  configJson: string;
  secretJson: string;
  secretMaskedSummary: string;
}

export interface ToolSpecSectionsProps {
  value: ToolSpecValue;
  onChange: (patch: Partial<ToolSpecValue>) => void;
  existingSecretVersion?: number | null;
  existingMaskedSummary?: string | null;
  onRotateSecret?: () => void;
}

/**
 * 私有工具的 v2 增量表单：受控写入 / 受控 HTTP、风险等级、HTTP 冻结配置与凭据。
 *
 * <p>凭据只提交明文一次（`secretJson`），保存后界面只显示掩码摘要与版本号；轮换走独立接口，
 * 「编辑表单里再填一次凭据」等同于轮换，因此这里同时提供明确的轮换入口。
 */
export default function ToolSpecSections({
  value,
  onChange,
  existingSecretVersion,
  existingMaskedSummary,
  onRotateSecret
}: ToolSpecSectionsProps) {
  const { t } = useI18n();
  const http = value.executorKind === 'HTTP';
  const config = parseHttpConfig(value.configJson);
  const applyConfig = (patch: Partial<PrivateToolHttpConfig>) =>
    onChange({ configJson: serializeHttpConfig({ ...config, ...patch }) });

  return (
    <Stack spacing={1.5}>
      <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1.25}>
        <TextField
          select
          size="small"
          label={t('agents.tool.executor')}
          value={value.executorKind}
          onChange={event =>
            onChange({
              executorKind: event.target.value,
              // 执行器决定配置形状：切到 HTTP 时给一份默认冻结配置，切走时清掉，避免残留脏字段。
              configJson:
                event.target.value === 'HTTP'
                  ? serializeHttpConfig(parseHttpConfig(value.configJson))
                  : '',
              specProtocol:
                event.target.value === 'HTTP' || event.target.value === 'WRITE'
                  ? 'private-tool-v2'
                  : 'private-tool-v1'
            })
          }
          helperText={t('agents.tool.executorHint')}
          sx={{ flex: 1 }}
        >
          <MenuItem value="READ">{t('agents.tool.executor.READ')}</MenuItem>
          <MenuItem value="SEARCH">{t('agents.tool.executor.SEARCH')}</MenuItem>
          <MenuItem value="WRITE">{t('agents.tool.executor.WRITE')}</MenuItem>
          <MenuItem value="HTTP">{t('agents.tool.executor.HTTP')}</MenuItem>
        </TextField>
        <TextField
          select
          size="small"
          label={t('agents.tool.risk')}
          value={value.riskLevel || 'LOW'}
          onChange={event => onChange({ riskLevel: event.target.value })}
          helperText={t('agents.tool.riskHint')}
          sx={{ width: 180 }}
        >
          <MenuItem value="LOW">{t('agents.tool.risk.LOW')}</MenuItem>
          <MenuItem value="MEDIUM">{t('agents.tool.risk.MEDIUM')}</MenuItem>
          <MenuItem value="HIGH">{t('agents.tool.risk.HIGH')}</MenuItem>
        </TextField>
      </Stack>

      {value.executorKind === 'WRITE' && (
        <Alert severity="warning">{t('agents.tool.writeNotice')}</Alert>
      )}

      {http && (
        <>
          <Divider />
          <Box>
            <Stack direction="row" spacing={0.75} sx={{ alignItems: 'center' }}>
              <Typography sx={{ fontSize: 13, fontWeight: 600 }}>
                {t('agents.tool.httpConfig')}
              </Typography>
              <Chip size="small" label="private-tool-v2" />
            </Stack>
            <Typography sx={{ fontSize: 11.5, color: googleTokens.textSecondary, mb: 0.75 }}>
              {t('agents.tool.httpConfigHint')}
            </Typography>
            <Stack spacing={1}>
              <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1.25}>
                <TextField
                  label={t('agents.tool.origin')}
                  size="small"
                  value={config.origin}
                  onChange={event => applyConfig({ origin: event.target.value })}
                  placeholder="https://api.example.com"
                  helperText={t('agents.tool.originHint')}
                  sx={{ flex: 1 }}
                />
                <TextField
                  select
                  label={t('agents.tool.method')}
                  size="small"
                  value={config.method}
                  onChange={event =>
                    applyConfig({ method: event.target.value as PrivateToolHttpConfig['method'] })
                  }
                  sx={{ width: 130 }}
                >
                  <MenuItem value="GET">GET</MenuItem>
                  <MenuItem value="POST">POST</MenuItem>
                  <MenuItem value="PUT">PUT</MenuItem>
                </TextField>
                <TextField
                  label={t('agents.tool.pathTemplate')}
                  size="small"
                  value={config.pathTemplate}
                  onChange={event => applyConfig({ pathTemplate: event.target.value })}
                  helperText={t('agents.tool.pathTemplateHint')}
                  sx={{ flex: 1 }}
                />
              </Stack>
              <TextField
                label={t('agents.tool.queryKeys')}
                size="small"
                value={config.allowedQueryKeys.join(', ')}
                onChange={event => applyConfig({ allowedQueryKeys: splitKeys(event.target.value) })}
                helperText={t('agents.tool.commaHint')}
              />
              <TextField
                label={t('agents.tool.pathPatterns')}
                size="small"
                value={config.allowedPathPatterns.join(', ')}
                onChange={event =>
                  applyConfig({ allowedPathPatterns: splitKeys(event.target.value) })
                }
                helperText={t('agents.tool.commaHint')}
              />
              <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1.25}>
                <TextField
                  label={t('agents.tool.maxBytes')}
                  size="small"
                  type="number"
                  value={config.maxBytes}
                  onChange={event =>
                    applyConfig({
                      maxBytes: Number(event.target.value) || DEFAULT_HTTP_CONFIG.maxBytes
                    })
                  }
                  helperText={t('agents.tool.maxBytesHint')}
                  sx={{ flex: 1 }}
                />
                <TextField
                  label={t('agents.tool.timeoutMs')}
                  size="small"
                  type="number"
                  value={config.timeoutMs}
                  onChange={event =>
                    applyConfig({
                      timeoutMs: Number(event.target.value) || DEFAULT_HTTP_CONFIG.timeoutMs
                    })
                  }
                  helperText={t('agents.tool.timeoutHint')}
                  sx={{ flex: 1 }}
                />
                <TextField
                  label={t('agents.tool.maxResponseBytes')}
                  size="small"
                  type="number"
                  value={config.maxResponseBytes}
                  onChange={event =>
                    applyConfig({
                      maxResponseBytes:
                        Number(event.target.value) || DEFAULT_HTTP_CONFIG.maxResponseBytes
                    })
                  }
                  helperText={t('agents.tool.maxResponseHint')}
                  sx={{ flex: 1 }}
                />
              </Stack>
            </Stack>
          </Box>

          <Divider />
          <Box>
            <Stack direction="row" spacing={0.75} sx={{ alignItems: 'center', mb: 0.5 }}>
              <Typography sx={{ fontSize: 13, fontWeight: 600 }}>
                {t('agents.tool.secret')}
              </Typography>
              {existingSecretVersion != null && (
                <Chip
                  size="small"
                  label={t('agents.tool.secretVersion', { version: existingSecretVersion })}
                />
              )}
              {onRotateSecret && (
                <Button size="small" startIcon={<KeyOutlined />} onClick={onRotateSecret}>
                  {t('agents.tool.rotateSecret')}
                </Button>
              )}
            </Stack>
            <Typography sx={{ fontSize: 11.5, color: googleTokens.textSecondary, mb: 0.75 }}>
              {t('agents.tool.secretHint')}
            </Typography>
            {existingMaskedSummary && (
              <Typography
                sx={{
                  fontSize: 11.5,
                  fontFamily: googleTokens.mono,
                  color: googleTokens.textSecondary
                }}
              >
                {t('agents.tool.maskedSummary', { summary: existingMaskedSummary })}
              </Typography>
            )}
            <Stack spacing={1}>
              <TextField
                label={t('agents.tool.secretJson')}
                size="small"
                multiline
                minRows={2}
                value={value.secretJson}
                onChange={event => onChange({ secretJson: event.target.value })}
                helperText={t('agents.tool.secretJsonHint')}
              />
              <TextField
                label={t('agents.tool.maskedInput')}
                size="small"
                value={value.secretMaskedSummary}
                onChange={event => onChange({ secretMaskedSummary: event.target.value })}
                helperText={t('agents.tool.maskedInputHint')}
              />
            </Stack>
          </Box>
        </>
      )}
    </Stack>
  );
}
