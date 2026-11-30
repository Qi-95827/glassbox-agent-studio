import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { I18nProvider } from '../../i18n/I18nProvider';
import BuiltInInternalsView from './BuiltInInternalsView';
import { agentsApi } from '../../api/agents';

vi.mock('../../api/agents', () => ({
  agentsApi: {
    catalog: vi.fn()
  }
}));

function renderView(props: Partial<React.ComponentProps<typeof BuiltInInternalsView>> = {}) {
  window.localStorage.setItem('agent_studio_locale', 'zh-CN');
  const onJumpToDiagram = props.onJumpToDiagram ?? vi.fn();
  return {
    onJumpToDiagram,
    ...render(
      <I18nProvider initialLocale="zh-CN">
        <BuiltInInternalsView onJumpToDiagram={onJumpToDiagram} {...props} />
      </I18nProvider>
    )
  };
}

describe('BuiltInInternalsView', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('filters safety guard classes by search query and jumps to diagram node', async () => {
    vi.mocked(agentsApi.catalog).mockResolvedValue([]);
    const { onJumpToDiagram } = renderView();

    const search = screen.getByTestId('internals-search-input');
    fireEvent.change(search, { target: { value: 'PinnedOutboundHttpClient' } });

    expect(screen.getByText('PinnedOutboundHttpClient')).toBeInTheDocument();
    expect(screen.queryByText('SecurityConfiguration')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '定位到架构图' }));
    expect(onJumpToDiagram).toHaveBeenCalledWith('safety-outbound-http', 'network-interceptor');
  });

  it('fuses live /api/agents/catalog roles when backend responds', async () => {
    vi.mocked(agentsApi.catalog).mockResolvedValue([
      {
        role: 'CODER',
        displayName: '开发 Agent',
        agentName: 'coder',
        version: 4,
        systemPrompt: 'prompt',
        declaredTools: ['WORKSPACE_READ', 'WORKSPACE_WRITE'],
        skills: [
          {
            id: 'AUTHORIZED_EDIT',
            name: '受控编辑',
            version: 1,
            guidance: 'guidance',
            contentSha256: 'abcdef1234567890'
          }
        ]
      }
    ]);

    renderView({ initialSection: 'agents' });

    await waitFor(() => {
      expect(screen.getByText(/已实时连接后端 \/api\/agents\/catalog/)).toBeInTheDocument();
    });
    expect(screen.getByText('开发 Agent')).toBeInTheDocument();
    expect(screen.getByText(/abcdef123456/)).toBeInTheDocument();
  });

  it('degrades gracefully to offline snapshot when catalog API fails', async () => {
    vi.mocked(agentsApi.catalog).mockRejectedValue(new Error('network down'));

    renderView({ initialSection: 'agents' });

    await waitFor(() => {
      expect(screen.getByText(/离线基线快照/)).toBeInTheDocument();
    });
    expect(screen.getByText('SkillId.AUTHORIZED_EDIT')).toBeInTheDocument();
    expect(screen.getByText('独立审查')).toBeInTheDocument();
  });

  it('switches across tools, workflows, archunit, engines, and migrations tabs cleanly', async () => {
    vi.mocked(agentsApi.catalog).mockResolvedValue([]);
    renderView();

    fireEvent.click(screen.getByRole('tab', { name: /内置工具/ }));
    expect(screen.getByText('WORKSPACE_WRITE')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('tab', { name: /模板与检查/ }));
    expect(screen.getByText('AuthorizedReadEvidenceCheck')).toBeInTheDocument();
    expect(screen.getByText('bug-fix v2')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('tab', { name: /ArchUnit 红线/ }));
    expect(screen.getByText('noPackageMayDependOnStudio')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('tab', { name: /运行时引擎/ }));
    expect(screen.getByText('WorkflowScheduler')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('tab', { name: /双库演进/ }));
    expect(screen.getByText('H2 V21')).toBeInTheDocument();
  });
});
