import { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  Box,
  Button,
  Chip,
  CircularProgress,
  Divider,
  Stack,
  TextField,
  Typography
} from '@mui/material';
import WorkbenchDialog from '../../components/typedWorkbenchDialog';
import { useToastMessage } from '../../components/useToastMessage';
import { useI18n } from '../../i18n/I18nProvider';
import { googleTokens } from '../../theme/googleTheme';
import { privateStudioApi } from '../../api/studio';
import type {
  PrivateAgentView,
  PrivateFunnelCropped,
  PrivateFunnelGrant,
  PrivateFunnelPreview
} from '../../types/studio';
import { linesToValues } from '../studio/studioDraft';

/** 漏斗预览对话框的输入。 */
export interface FunnelPreviewDialogProps {
  open: boolean;
  agent: PrivateAgentView | null;
  onClose: () => void;
}

function shortDigest(value: string | null | undefined): string {
  if (!value) return '—';
  return `${value.slice(0, 12)}…`;
}

function GrantRow({ grant }: { grant: PrivateFunnelGrant }) {
  const { t } = useI18n();
  return (
    <Box
      sx={{
        border: `1px solid ${googleTokens.outline}`,
        borderRadius: 2.5,
        px: 1.1,
        py: 0.8
      }}
    >
      <Stack direction="row" spacing={0.6} sx={{ alignItems: 'center', flexWrap: 'wrap' }}>
        <Typography sx={{ fontSize: 12.5, fontWeight: 600, flex: 1, minWidth: 0 }}>
          {grant.exposedName}
        </Typography>
        <Chip size="small" label={grant.effect} />
        <Chip size="small" label={t('agents.funnel.risk', { level: grant.minimumRiskLevel })} />
      </Stack>
      <Typography sx={{ fontSize: 10.5, color: googleTokens.textSecondary, mt: 0.3 }}>
        {grant.sourceKind} · {grant.sourceId} v{grant.sourceVersion} ·{' '}
        {t('agents.funnel.digest', { digest: shortDigest(grant.specSha256) })}
      </Typography>
      {grant.allowedPaths.length > 0 && (
        <Typography sx={{ fontSize: 10.5, color: googleTokens.textSecondary, mt: 0.2 }}>
          {t('agents.funnel.allowedPaths', { paths: grant.allowedPaths.join(', ') })}
        </Typography>
      )}
      {grant.allowedExtensions.length > 0 && (
        <Typography sx={{ fontSize: 10.5, color: googleTokens.textSecondary }}>
          {t('agents.funnel.allowedExtensions', {
            extensions: grant.allowedExtensions.join(', ')
          })}
        </Typography>
      )}
    </Box>
  );
}

function CroppedRow({ crop }: { crop: PrivateFunnelCropped }) {
  const { t } = useI18n();
  const key = `agents.funnel.reason.${crop.reasonCode}`;
  const localized = t(key);
  return (
    <Box
      sx={{
        border: `1px solid ${googleTokens.outline}`,
        borderRadius: 2.5,
        px: 1.1,
        py: 0.8,
        bgcolor: googleTokens.warningBg
      }}
    >
      <Stack direction="row" spacing={0.6} sx={{ alignItems: 'center', flexWrap: 'wrap' }}>
        <Typography sx={{ fontSize: 12.5, fontWeight: 600, flex: 1, minWidth: 0 }}>
          {crop.exposedName}
        </Typography>
        <Chip size="small" label={crop.reasonCode} sx={{ fontFamily: googleTokens.mono }} />
      </Stack>
      <Typography sx={{ fontSize: 11.5, mt: 0.3, color: googleTokens.warningFg }}>
        {localized === key ? t('agents.funnel.unknownReason') : localized}
      </Typography>
      {crop.reason && (
        // 服务端原因原样保留：它是裁剪判定的证据，不翻译也不改写。
        <Typography sx={{ fontSize: 10.5, color: googleTokens.textSecondary, mt: 0.2 }}>
          {crop.reason}
        </Typography>
      )}
    </Box>
  );
}

/**
 * 同源权限漏斗预览。
 *
 * <p>左栏是真正会授予的工具契约，右栏是被裁剪项与稳定原因码；两者都来自服务端的运行期授权解析，
 * 因此这里显示的就是「同一版本在运行期会拿到什么」，不是前端的估算。
 */
export default function FunnelPreviewDialog({ open, agent, onClose }: FunnelPreviewDialogProps) {
  const { t } = useI18n();
  const toast = useToastMessage();
  const [readPaths, setReadPaths] = useState('');
  const [writePaths, setWritePaths] = useState('');
  const [selectedTools, setSelectedTools] = useState<string[]>([]);
  const [result, setResult] = useState<PrivateFunnelPreview | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  const version = agent?.currentVersion ?? 0;
  const publishable = version >= 1;
  const mcpTools = useMemo(() => agent?.mcpTools ?? [], [agent]);

  useEffect(() => {
    if (!open) return;
    setReadPaths('');
    setWritePaths('');
    setSelectedTools(mcpTools.map(tool => tool.toolName));
    setResult(null);
    setError('');
  }, [open, agent?.id, mcpTools]);

  const preview = async () => {
    if (!agent) return;
    setBusy(true);
    setError('');
    try {
      const view = await privateStudioApi.previewFunnel({
        agentId: agent.id,
        version,
        permissionRole: agent.permissionRole,
        readPaths: linesToValues(readPaths),
        writePaths: linesToValues(writePaths),
        mcpToolNames: selectedTools
      });
      setResult(view);
    } catch (failure) {
      setError((failure as Error).message);
      toast.error((failure as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <WorkbenchDialog
      open={open}
      onCancel={onClose}
      width={980}
      title={t('agents.funnel.title', { name: agent?.name ?? '' })}
      subtitle={t('agents.funnel.subtitle')}
      footer={
        <Box sx={{ px: 2.5, pb: 2, pt: 0.5, display: 'flex', gap: 1, justifyContent: 'flex-end' }}>
          <Button onClick={onClose}>{t('common.close')}</Button>
          <Button
            variant="contained"
            onClick={preview}
            loading={busy}
            disabled={!publishable || busy}
          >
            {t('agents.funnel.run')}
          </Button>
        </Box>
      }
    >
      <Stack spacing={1.5} sx={{ pt: 0.5 }}>
        <Alert severity="info">{t('agents.funnel.sameSource')}</Alert>
        {!publishable && <Alert severity="warning">{t('agents.funnel.needPublish')}</Alert>}
        {error && <Alert severity="error">{error}</Alert>}

        <Stack direction="row" spacing={0.75} sx={{ alignItems: 'center', flexWrap: 'wrap' }}>
          <Chip size="small" label={t('agents.funnel.version', { version })} />
          <Chip
            size="small"
            label={t('agents.funnel.role', { role: agent?.permissionRole ?? '—' })}
          />
          <Chip size="small" label={agent?.specProtocol ?? 'private-agent-v1'} />
        </Stack>

        <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1.25}>
          <TextField
            label={t('agents.funnel.readPaths')}
            size="small"
            multiline
            minRows={2}
            value={readPaths}
            onChange={event => setReadPaths(event.target.value)}
            helperText={t('agents.funnel.pathsHint')}
            sx={{ flex: 1 }}
          />
          <TextField
            label={t('agents.funnel.writePaths')}
            size="small"
            multiline
            minRows={2}
            value={writePaths}
            onChange={event => setWritePaths(event.target.value)}
            helperText={t('agents.funnel.writePathsHint')}
            sx={{ flex: 1 }}
          />
        </Stack>

        {mcpTools.length > 0 && (
          <Box>
            <Typography sx={{ fontSize: 12, fontWeight: 600, mb: 0.5 }}>
              {t('agents.funnel.mcpSubset')}
            </Typography>
            <Stack direction="row" spacing={0.6} useFlexGap sx={{ flexWrap: 'wrap' }}>
              {mcpTools.map(tool => {
                const active = selectedTools.includes(tool.toolName);
                return (
                  <Chip
                    key={`${tool.serverId}:${tool.toolName}`}
                    size="small"
                    label={`${tool.serverSlug ?? tool.serverId}::${tool.toolName}`}
                    color={active ? 'primary' : 'default'}
                    variant={active ? 'filled' : 'outlined'}
                    onClick={() =>
                      setSelectedTools(previous =>
                        previous.includes(tool.toolName)
                          ? previous.filter(item => item !== tool.toolName)
                          : [...previous, tool.toolName]
                      )
                    }
                  />
                );
              })}
            </Stack>
            <Typography sx={{ fontSize: 10.5, color: googleTokens.textSecondary, mt: 0.4 }}>
              {t('agents.funnel.mcpHint')}
            </Typography>
          </Box>
        )}

        {busy && (
          <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
            <CircularProgress size={16} />
            <Typography variant="body2" color="text.secondary">
              {t('agents.funnel.loading')}
            </Typography>
          </Stack>
        )}

        {result && (
          <>
            <Divider />
            <Stack direction="row" spacing={0.75} sx={{ alignItems: 'center' }}>
              <Typography sx={{ fontSize: 13, fontWeight: 600 }}>
                {t('agents.funnel.specDigest', { digest: shortDigest(result.specSha256) })}
              </Typography>
            </Stack>
            <Box
              sx={{
                display: 'grid',
                gridTemplateColumns: { xs: '1fr', md: '1fr 1fr' },
                gap: 1.25
              }}
            >
              <Box data-testid="funnel-granted">
                <Typography sx={{ fontSize: 12.5, fontWeight: 600, mb: 0.6 }}>
                  {t('agents.funnel.granted', { count: result.granted.length })}
                </Typography>
                <Stack spacing={0.6}>
                  {result.granted.length === 0 && (
                    <Typography sx={{ fontSize: 11.5 }} color="text.secondary">
                      {t('agents.funnel.grantedEmpty')}
                    </Typography>
                  )}
                  {result.granted.map(grant => (
                    <GrantRow
                      key={`${grant.sourceKind}:${grant.sourceId}:${grant.exposedName}`}
                      grant={grant}
                    />
                  ))}
                </Stack>
              </Box>
              <Box data-testid="funnel-cropped">
                <Typography sx={{ fontSize: 12.5, fontWeight: 600, mb: 0.6 }}>
                  {t('agents.funnel.cropped', { count: result.cropped.length })}
                </Typography>
                <Stack spacing={0.6}>
                  {result.cropped.length === 0 && (
                    <Typography sx={{ fontSize: 11.5 }} color="text.secondary">
                      {t('agents.funnel.croppedEmpty')}
                    </Typography>
                  )}
                  {result.cropped.map(crop => (
                    <CroppedRow
                      key={`${crop.sourceKind}:${crop.sourceId}:${crop.exposedName}`}
                      crop={crop}
                    />
                  ))}
                </Stack>
              </Box>
            </Box>
            {result.notes.length > 0 && (
              <Box
                sx={{
                  border: `1px dashed ${googleTokens.outlineStrong}`,
                  borderRadius: 2.5,
                  px: 1.25,
                  py: 0.9
                }}
              >
                <Typography sx={{ fontSize: 11, fontWeight: 600, mb: 0.3 }}>
                  {t('agents.funnel.notes')}
                </Typography>
                {result.notes.map(note => (
                  <Typography
                    key={note}
                    sx={{ fontSize: 11.5, color: googleTokens.textSecondary, lineHeight: 1.5 }}
                  >
                    {note}
                  </Typography>
                ))}
              </Box>
            )}
          </>
        )}
      </Stack>
    </WorkbenchDialog>
  );
}
