import { Alert, Box, Button, Chip, Stack, Typography } from '@mui/material';
import { WorkbenchDialog } from '../../components/typedWorkbenchDialog';
import { useI18n } from '../../i18n/I18nProvider';
import { useQuery } from '@tanstack/react-query';
import { studioApi } from '../../api/studio';
import { dateTime } from '../../utils/format';
import { googleTokens } from '../../theme/googleTheme';
import { scopeLabel } from './studioDraft';

/** 版本列表对话框的输入。 */
export interface VersionListDialogProps {
  open: boolean;
  blueprintId: string | null;
  onClose: () => void;
}

/**
 * 已发布版本列表。
 *
 * <p>版本是发布时的只读快照：这里只读展示摘要与范围，启动入口在顶栏（固定使用当前版本）。
 */
export default function VersionListDialog({ open, blueprintId, onClose }: VersionListDialogProps) {
  const { t, locale } = useI18n();
  const versionsQuery = useQuery({
    queryKey: ['studio-versions', blueprintId],
    queryFn: () => studioApi.versions(blueprintId as string),
    enabled: open && Boolean(blueprintId)
  });
  const versions = versionsQuery.data ?? [];

  return (
    <WorkbenchDialog
      open={open}
      onCancel={onClose}
      width={720}
      title={t('studio.versions.title')}
      subtitle={t('studio.versions.subtitle')}
      footer={
        <Box sx={{ px: 2.5, pb: 2, pt: 0.5, display: 'flex', justifyContent: 'flex-end' }}>
          <Button onClick={onClose}>{t('studio.versions.close')}</Button>
        </Box>
      }
    >
      <Stack spacing={1} sx={{ pt: 0.5 }}>
        {versionsQuery.error && (
          <Alert severity="error">{(versionsQuery.error as Error).message}</Alert>
        )}
        {!versionsQuery.isLoading && versions.length === 0 && (
          <Typography variant="body2" color="text.secondary">
            {t('studio.versions.empty')}
          </Typography>
        )}
        {versions.map(version => (
          <Box
            key={version.version}
            sx={{
              border: `1px solid ${googleTokens.outline}`,
              borderRadius: 3,
              px: 1.5,
              py: 1.1
            }}
          >
            <Stack direction="row" spacing={1} sx={{ alignItems: 'center', flexWrap: 'wrap' }}>
              <Chip size="small" label={`v${version.version}`} />
              <Typography sx={{ fontSize: 12.5, flex: 1 }}>
                {dateTime(version.createdAt, locale)}
              </Typography>
            </Stack>
            <Typography
              sx={{
                fontSize: 11,
                color: googleTokens.textSecondary,
                fontFamily: googleTokens.mono,
                mt: 0.5
              }}
            >
              {t('studio.versions.meta', {
                scope: scopeLabel(String(version.requiredScope), t),
                attempts: version.maxAttempts
              })}
            </Typography>
            <Typography
              sx={{
                fontSize: 11,
                color: googleTokens.textSecondary,
                fontFamily: googleTokens.mono,
                wordBreak: 'break-all'
              }}
            >
              {t('studio.versions.digest', { digest: version.graphSha256 })}
            </Typography>
          </Box>
        ))}
      </Stack>
    </WorkbenchDialog>
  );
}
