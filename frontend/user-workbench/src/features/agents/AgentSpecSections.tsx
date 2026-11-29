import {
  Alert,
  Box,
  Checkbox,
  Chip,
  Divider,
  FormControlLabel,
  MenuItem,
  Stack,
  TextField,
  Typography
} from '@mui/material';
import { useQuery } from '@tanstack/react-query';
import { useI18n } from '../../i18n/I18nProvider';
import { mcpApi } from '../../api/mcp';
import { googleTokens } from '../../theme/googleTheme';
import type {
  PrivateBudgetSpec,
  PrivateMcpToolRef,
  PrivatePromptSections
} from '../../types/studio';

/** 六个内置工具：与后端 `ToolKind` 的私有 Agent 白名单一致。 */
export const BUILTIN_TOOL_KINDS = [
  'WORKSPACE_READ',
  'WORKSPACE_SEARCH',
  'WORKSPACE_WRITE',
  'SIMULATED_INSPECTION',
  'KNOWLEDGE_SEARCH',
  'CONTEXT_ARTIFACT_READ'
] as const;

/** Agent 编辑器中与 v2 有关的那部分表单。 */
export interface AgentSpecValue {
  specProtocol: string;
  builtinTools: string[];
  mcpTools: PrivateMcpToolRef[];
  defaultBudget: PrivateBudgetSpec | null;
  promptSections: PrivatePromptSections;
}

export interface AgentSpecSectionsProps {
  value: AgentSpecValue;
  onChange: (patch: Partial<AgentSpecValue>) => void;
}

/** MCP 目录行（`GET /api/mcp-servers`）：只声明勾选需要的列。 */
interface McpToolRow {
  id?: string;
  name: string;
  description?: string | null;
  riskLevel?: string | null;
  enabled?: boolean;
}

interface McpServerRow {
  id: string;
  name: string;
  slug: string;
  enabled?: boolean;
  tools?: McpToolRow[];
}

/** 已选 MCP 引用的唯一键：服务器 + 工具名。 */
export function mcpRefKey(ref: PrivateMcpToolRef): string {
  return `${ref.serverId}::${ref.toolName}`;
}

function numberOrNull(text: string): number | null {
  if (text.trim() === '') return null;
  const value = Number(text);
  return Number.isFinite(value) ? Math.round(value) : null;
}

/**
 * 私有 Agent 的 v2 增量表单：内置工具白名单、MCP 子集、默认预算、结构化 Prompt 四段。
 *
 * <p>协议选择是显式的：`private-agent-v1` 的内置能力按历史角色推导，这里不展示白名单，避免「编辑一次就被
 * 悄悄降权」。只有选择 v2 时才按白名单精确授予，且空数组真的等于授予 0 项。
 */
export default function AgentSpecSections({ value, onChange }: AgentSpecSectionsProps) {
  const { t } = useI18n();
  const v2 = value.specProtocol === 'private-agent-v2';
  const serversQuery = useQuery({
    queryKey: ['mcp-servers'],
    queryFn: () => mcpApi.list(),
    enabled: v2
  });
  const servers = (serversQuery.data ?? []) as unknown as McpServerRow[];
  const selectedKeys = new Set(value.mcpTools.map(mcpRefKey));
  const catalogKeys = new Set<string>();

  const toggleBuiltin = (kind: string, checked: boolean) => {
    const next = checked
      ? [...value.builtinTools, kind]
      : value.builtinTools.filter(item => item !== kind);
    onChange({ builtinTools: Array.from(new Set(next)) });
  };

  const toggleMcp = (server: McpServerRow, tool: McpToolRow, checked: boolean) => {
    const key = `${server.id}::${tool.name}`;
    if (checked) {
      onChange({
        mcpTools: [
          ...value.mcpTools,
          {
            serverId: server.id,
            serverSlug: server.slug,
            toolName: tool.name,
            // 目录接口不返回 schema 摘要：留空表示按运行期当前 schema 校验，只固定风险快照。
            pinnedSchemaSha256: null,
            pinnedRiskLevel: tool.riskLevel ?? 'LOW'
          }
        ]
      });
      return;
    }
    onChange({ mcpTools: value.mcpTools.filter(item => mcpRefKey(item) !== key) });
  };

  const budget = value.defaultBudget;

  return (
    <Stack spacing={1.5}>
      <TextField
        select
        size="small"
        label={t('agents.spec.protocol')}
        value={value.specProtocol}
        onChange={event => onChange({ specProtocol: event.target.value })}
        helperText={t('agents.spec.protocolHint')}
      >
        <MenuItem value="private-agent-v1">{t('agents.spec.protocolV1')}</MenuItem>
        <MenuItem value="private-agent-v2">{t('agents.spec.protocolV2')}</MenuItem>
      </TextField>

      {!v2 && <Alert severity="info">{t('agents.spec.v1Notice')}</Alert>}

      {v2 && (
        <>
          <Divider />
          <Box>
            <Stack direction="row" spacing={0.75} sx={{ alignItems: 'center' }}>
              <Typography sx={{ fontSize: 13, fontWeight: 600 }}>
                {t('agents.spec.builtin')}
              </Typography>
              <Chip size="small" label={`${value.builtinTools.length}`} />
            </Stack>
            <Typography sx={{ fontSize: 11.5, color: googleTokens.textSecondary, mb: 0.5 }}>
              {t('agents.spec.builtinHint')}
            </Typography>
            <Stack direction="row" useFlexGap sx={{ flexWrap: 'wrap' }}>
              {BUILTIN_TOOL_KINDS.map(kind => (
                <FormControlLabel
                  key={kind}
                  sx={{ mr: 1.5 }}
                  control={
                    <Checkbox
                      size="small"
                      checked={value.builtinTools.includes(kind)}
                      onChange={event => toggleBuiltin(kind, event.target.checked)}
                    />
                  }
                  label={
                    <Typography sx={{ fontSize: 12 }}>
                      {t(`agents.spec.builtin.${kind}`)}
                    </Typography>
                  }
                />
              ))}
            </Stack>
          </Box>

          <Divider />
          <Box>
            <Stack direction="row" spacing={0.75} sx={{ alignItems: 'center' }}>
              <Typography sx={{ fontSize: 13, fontWeight: 600 }}>{t('agents.spec.mcp')}</Typography>
              <Chip size="small" label={`${value.mcpTools.length}`} />
            </Stack>
            <Typography sx={{ fontSize: 11.5, color: googleTokens.textSecondary, mb: 0.75 }}>
              {t('agents.spec.mcpHint')}
            </Typography>
            {serversQuery.isLoading && (
              <Typography sx={{ fontSize: 11.5 }} color="text.secondary">
                {t('common.loading')}
              </Typography>
            )}
            {!serversQuery.isLoading && servers.length === 0 && (
              <Typography sx={{ fontSize: 11.5 }} color="text.secondary">
                {t('agents.spec.mcpEmpty')}
              </Typography>
            )}
            <Stack spacing={0.5}>
              {servers.map(server => (
                <Box
                  key={server.id}
                  sx={{
                    border: `1px solid ${googleTokens.outline}`,
                    borderRadius: 2,
                    px: 1,
                    py: 0.6
                  }}
                >
                  <Typography sx={{ fontSize: 12, fontWeight: 500 }}>
                    {server.name} · {server.slug}
                    {server.enabled === false ? ` · ${t('agents.spec.mcpDisabled')}` : ''}
                  </Typography>
                  <Stack direction="row" useFlexGap sx={{ flexWrap: 'wrap' }}>
                    {(server.tools ?? [])
                      .filter(tool => tool.enabled !== false)
                      .map(tool => {
                        const key = `${server.id}::${tool.name}`;
                        catalogKeys.add(key);
                        return (
                          <FormControlLabel
                            key={tool.name}
                            sx={{ mr: 1.5 }}
                            control={
                              <Checkbox
                                size="small"
                                checked={selectedKeys.has(key)}
                                onChange={event => toggleMcp(server, tool, event.target.checked)}
                              />
                            }
                            label={
                              <Typography sx={{ fontSize: 11.5 }}>
                                {tool.name}
                                {tool.riskLevel ? ` · ${tool.riskLevel}` : ''}
                              </Typography>
                            }
                          />
                        );
                      })}
                  </Stack>
                </Box>
              ))}
            </Stack>
            {value.mcpTools.some(ref => !catalogKeys.has(mcpRefKey(ref))) && (
              <Alert severity="warning" sx={{ mt: 0.75 }}>
                {t('agents.spec.mcpMissing')}
              </Alert>
            )}
          </Box>

          <Divider />
          <Box>
            <Typography sx={{ fontSize: 13, fontWeight: 600 }}>
              {t('agents.spec.budget')}
            </Typography>
            <FormControlLabel
              control={
                <Checkbox
                  size="small"
                  checked={Boolean(budget)}
                  onChange={event =>
                    onChange({
                      defaultBudget: event.target.checked
                        ? { maxModelCalls: null, maxToolCalls: null }
                        : null
                    })
                  }
                />
              }
              label={<Typography sx={{ fontSize: 12 }}>{t('agents.spec.budgetCustom')}</Typography>}
            />
            {budget && (
              <Stack direction="row" spacing={1}>
                <TextField
                  label={t('agents.spec.maxModelCalls')}
                  size="small"
                  type="number"
                  value={budget.maxModelCalls ?? ''}
                  onChange={event =>
                    onChange({
                      defaultBudget: {
                        maxModelCalls: numberOrNull(event.target.value),
                        maxToolCalls: budget.maxToolCalls
                      }
                    })
                  }
                  sx={{ flex: 1 }}
                />
                <TextField
                  label={t('agents.spec.maxToolCalls')}
                  size="small"
                  type="number"
                  value={budget.maxToolCalls ?? ''}
                  onChange={event =>
                    onChange({
                      defaultBudget: {
                        maxModelCalls: budget.maxModelCalls,
                        maxToolCalls: numberOrNull(event.target.value)
                      }
                    })
                  }
                  sx={{ flex: 1 }}
                />
              </Stack>
            )}
          </Box>

          <Divider />
          <Box>
            <Typography sx={{ fontSize: 13, fontWeight: 600 }}>
              {t('agents.spec.prompt')}
            </Typography>
            <Typography sx={{ fontSize: 11.5, color: googleTokens.textSecondary, mb: 0.75 }}>
              {t('agents.spec.promptHint')}
            </Typography>
            <Stack spacing={1}>
              {(['context', 'method', 'constraints', 'output'] as const).map(section => (
                <TextField
                  key={section}
                  label={t(`agents.spec.promptSection.${section}`)}
                  size="small"
                  multiline
                  minRows={2}
                  value={value.promptSections?.[section] ?? ''}
                  onChange={event =>
                    onChange({
                      promptSections: {
                        ...value.promptSections,
                        [section]: event.target.value
                      }
                    })
                  }
                />
              ))}
            </Stack>
          </Box>
        </>
      )}
    </Stack>
  );
}
