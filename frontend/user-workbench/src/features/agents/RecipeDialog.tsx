import { Alert, Box, Button, Stack, Typography } from '@mui/material';
import DownloadOutlined from '@mui/icons-material/DownloadOutlined';
import { useQuery } from '@tanstack/react-query';
import WorkbenchDialog from '../../components/typedWorkbenchDialog';
import { useI18n } from '../../i18n/I18nProvider';
import { googleTokens } from '../../theme/googleTheme';
import { privateStudioApi } from '../../api/studio';
import type { PrivateAgentView } from '../../types/studio';

/** 配方对话框的输入。 */
export interface RecipeDialogProps {
  open: boolean;
  agent: PrivateAgentView | null;
  onClose: () => void;
}

/**
 * 无密钥配方：JSON 原文 + Markdown 下载。
 *
 * <p>配方是固定版本的只读声明（协议、摘要、白名单、工具摘要与凭据版本号），**不含任何凭据密文或明文**；
 * `.md` 由服务端渲染成 `text/markdown`，走浏览器原生下载，不在前端拼装。
 */
export default function RecipeDialog({ open, agent, onClose }: RecipeDialogProps) {
  const { t } = useI18n();
  const version = agent?.currentVersion ?? 0;
  const recipeQuery = useQuery({
    queryKey: ['agent-recipe', agent?.id ?? '', version],
    queryFn: () => privateStudioApi.recipe(agent?.id as string, version),
    enabled: open && Boolean(agent?.id) && version >= 1
  });
  const recipe = recipeQuery.data ?? null;
  const json = recipe ? JSON.stringify(recipe, null, 2) : '';

  return (
    <WorkbenchDialog
      open={open}
      onCancel={onClose}
      width={900}
      title={t('agents.recipe.title', { name: agent?.name ?? '' })}
      subtitle={t('agents.recipe.subtitle')}
      footer={
        <Box sx={{ px: 2.5, pb: 2, pt: 0.5, display: 'flex', gap: 1, justifyContent: 'flex-end' }}>
          <Button onClick={onClose}>{t('common.close')}</Button>
          <Button
            component="a"
            href={agent ? privateStudioApi.recipeUrl(agent.id, version) : undefined}
            download
            variant="outlined"
            startIcon={<DownloadOutlined />}
            disabled={!agent || version < 1}
          >
            {t('agents.recipe.download')}
          </Button>
        </Box>
      }
    >
      <Stack spacing={1.25} sx={{ pt: 0.5 }}>
        <Alert severity="success">{t('agents.recipe.noSecret')}</Alert>
        {version < 1 && <Alert severity="warning">{t('agents.recipe.needPublish')}</Alert>}
        {recipeQuery.error && (
          <Alert severity="error">{(recipeQuery.error as Error).message}</Alert>
        )}
        <Typography sx={{ fontSize: 11.5, color: googleTokens.textSecondary }}>
          {t('agents.recipe.version', { version })}
        </Typography>
        {json && (
          <Typography
            component="pre"
            data-testid="recipe-json"
            sx={{
              m: 0,
              bgcolor: googleTokens.canvas,
              border: `1px solid ${googleTokens.outline}`,
              borderRadius: 2,
              px: 1.5,
              py: 1.2,
              maxHeight: 420,
              overflow: 'auto',
              fontSize: 11.5,
              fontFamily: googleTokens.mono,
              whiteSpace: 'pre-wrap',
              wordBreak: 'break-word'
            }}
          >
            {json}
          </Typography>
        )}
      </Stack>
    </WorkbenchDialog>
  );
}
