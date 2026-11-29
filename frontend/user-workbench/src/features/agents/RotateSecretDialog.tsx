import { useEffect, useState } from 'react';
import { Alert, Stack, TextField, Typography } from '@mui/material';
import { useQueryClient } from '@tanstack/react-query';
import WorkbenchDialog from '../../components/typedWorkbenchDialog';
import { useToastMessage } from '../../components/useToastMessage';
import { useI18n } from '../../i18n/I18nProvider';
import { privateStudioApi } from '../../api/studio';
import type { PrivateToolView } from '../../types/studio';
import { googleTokens } from '../../theme/googleTheme';

/** 轮换凭据对话框的输入。 */
export interface RotateSecretDialogProps {
  open: boolean;
  tool: PrivateToolView | null;
  onClose: () => void;
  onRotated?: (tool: PrivateToolView) => void;
}

/**
 * 轮换受控 HTTP 工具的凭据。
 *
 * <p>凭据明文只在这一次请求里出现：服务端加密落库后只返回新的版本号与掩码摘要，界面不再保留明文。
 * 因此提交成功后会立刻清空输入框，避免用户以为「已保存的明文还能再看到」。
 */
export default function RotateSecretDialog({
  open,
  tool,
  onClose,
  onRotated
}: RotateSecretDialogProps) {
  const { t } = useI18n();
  const toast = useToastMessage();
  const queryClient = useQueryClient();
  const [secretJson, setSecretJson] = useState('');
  const [maskedSummary, setMaskedSummary] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    if (!open) return;
    setSecretJson('');
    setMaskedSummary('');
    setError('');
  }, [open, tool?.id]);

  const rotate = async () => {
    if (!tool) return;
    if (!secretJson.trim()) {
      setError(t('agents.rotate.secretRequired'));
      return;
    }
    setBusy(true);
    setError('');
    try {
      const updated = await privateStudioApi.rotateToolSecret(tool.id, {
        secretJson: secretJson.trim(),
        maskedSummary: maskedSummary.trim() || null
      });
      toast.success(t('agents.rotate.done', { version: updated.secretVersion ?? '—' }));
      queryClient.invalidateQueries({ queryKey: ['my-tools'] });
      setSecretJson('');
      onRotated?.(updated);
      onClose();
    } catch (failure) {
      setError((failure as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <WorkbenchDialog
      open={open}
      onCancel={onClose}
      onOk={rotate}
      confirmLoading={busy}
      okText={t('agents.rotate.submit')}
      width={640}
      title={t('agents.rotate.title', { name: tool?.name ?? '' })}
      subtitle={t('agents.rotate.subtitle')}
    >
      <Stack spacing={1.5} sx={{ pt: 0.5 }}>
        {error && <Alert severity="error">{error}</Alert>}
        <Alert severity="info">{t('agents.rotate.notice')}</Alert>
        {tool?.secretMaskedSummary && (
          <Typography sx={{ fontSize: 11.5, fontFamily: googleTokens.mono }} color="text.secondary">
            {t('agents.rotate.current', { summary: tool.secretMaskedSummary })}
          </Typography>
        )}
        <TextField
          label={t('agents.rotate.secretJson')}
          size="small"
          multiline
          minRows={3}
          value={secretJson}
          onChange={event => setSecretJson(event.target.value)}
          helperText={t('agents.rotate.secretJsonHint')}
          autoFocus
        />
        <TextField
          label={t('agents.rotate.masked')}
          size="small"
          value={maskedSummary}
          onChange={event => setMaskedSummary(event.target.value)}
          helperText={t('agents.rotate.maskedHint')}
        />
      </Stack>
    </WorkbenchDialog>
  );
}
