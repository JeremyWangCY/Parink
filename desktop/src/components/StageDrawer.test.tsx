import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, installMiniDom } from '../test/setupDom';
import type { CharacterCard, ChatSummary, ModelProfile, PluginContributionBundle } from '../types';

const apiMocks = vi.hoisted(() => ({
  listPluginContributions: vi.fn<() => Promise<PluginContributionBundle[]>>(async () => []),
  runPluginAction: vi.fn(async () => '动作已执行'),
  previewPrompt: vi.fn(async () => ({ tokens: 120, activatedWorldBook: ['茶馆设定'], messages: [] })),
  usageStats: vi.fn(async () => null),
  listSheets: vi.fn(async () => []),
  getTableData: vi.fn(async () => ({})),
}));

vi.mock('../lib/api', () => ({
  api: apiMocks,
}));

import { ConfirmProvider } from './ConfirmDialog';
import { StageDrawer } from './StageDrawer';

const card: CharacterCard = {
  raw: {},
  spec: 'chara_card_v3',
  name: '林雾',
  description: '',
  personality: '',
  scenario: '',
  firstMes: '你好',
  mesExample: '',
  systemPrompt: '',
  postHistoryInstructions: '',
  creatorNotes: '',
  creator: '',
  characterVersion: '',
  tags: [],
  alternateGreetings: [],
  book: null,
};

const chat: ChatSummary = {
  id: 'chat-1',
  cardId: 'card-1',
  title: '雨夜对话',
  openingId: 'primary',
  createdAt: 1,
  updatedAt: 2,
  preview: null,
  floors: 1,
};

const profiles: ModelProfile[] = [
  { id: 'p1', name: 'DeepSeek', kind: 'openai', endpoint: '', model: 'deepseek-chat', temperature: 0.8, maxTokens: 4096, updatedAt: 1 },
];

describe('StageDrawer 移动端对话详情抽屉', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('支持本局/状态/本轮三页切换、快捷工具跳转与插件会话动作分发', async () => {
    apiMocks.listPluginContributions.mockResolvedValue([
      {
        pluginId: 'helper-1',
        pluginName: '跑团助手',
        disabledSlots: [],
        contributes: {
          composerActions: [],
          composerTools: [],
          messageActions: [],
          sessionActions: [
            { id: 'insert-act', label: '填入动作', effect: { type: 'insert', text: '观察四周环境' } },
            { id: 'run-act', label: '远程动作' },
          ],
          composerStrip: [],
          turnNote: [],
          panels: [],
        },
      },
    ]);

    const { doc, body } = installMiniDom({ matchesMobile: true });
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    const onFillDraft = vi.fn();
    const onClose = vi.fn();
    const onOpenDice = vi.fn();
    const notify = vi.fn();

    act(() => {
      root.render(
        <ConfirmProvider>
          <StageDrawer
            open={true}
            initialTab="session"
            chat={chat}
            card={card}
            messages={[]}
            generation={null}
            profiles={profiles}
            profileId="p1"
            onProfileChange={vi.fn()}
            memoryOptions={[]}
            onSaveVariables={async () => undefined}
            onOpenCardStudio={vi.fn()}
            onOpenWorldbooks={vi.fn()}
            onOpenStory={vi.fn()}
            onOpenDice={onOpenDice}
            onOpenSearch={vi.fn()}
            onOpenGallery={vi.fn()}
            onOpenPlugins={vi.fn()}
            onOpenSettings={vi.fn()}
            onFork={vi.fn()}
            onExportChat={vi.fn()}
            onExportNovel={vi.fn()}
            onCardUpdated={async () => undefined}
            onDiceOutcome={vi.fn()}
            onFillDraft={onFillDraft}
            onClose={onClose}
            notify={notify}
          />
        </ConfirmProvider>,
      );
    });
    await flushPromises();

    // 快捷按钮：骰子检定触发 onClose + onOpenDice
    const diceBtn = container.querySelectorAll('button').find((b: any) => b.textContent.includes('骰子检定'));
    act(() => { diceBtn.click(); });
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(onOpenDice).toHaveBeenCalledTimes(1);

    // 插件会话动作：insert 效果填入草稿
    const insertBtn = container.querySelectorAll('button').find((b: any) => b.textContent.includes('填入动作'));
    act(() => { insertBtn.click(); });
    expect(onFillDraft).toHaveBeenCalledWith('观察四周环境');

    // 插件会话动作：无静态 effect 时调用 api.runPluginAction 并 toast
    const runBtn = container.querySelectorAll('button').find((b: any) => b.textContent.includes('远程动作'));
    act(() => { runBtn.click(); });
    await flushPromises();
    expect(apiMocks.runPluginAction).toHaveBeenCalledWith(expect.objectContaining({
      pluginId: 'helper-1',
      actionId: 'run-act',
      surface: 'session',
      chatId: 'chat-1',
    }));
    expect(notify).toHaveBeenCalledWith('跑团助手：动作已执行');

    // 切换到「状态」与「本轮」页签
    const tabBtns = container.querySelectorAll('[role="tab"]');
    expect(tabBtns.length).toBe(3);
    act(() => { tabBtns[1].click(); });
    await flushPromises();
    expect(container.querySelector('#parink-inspector')).not.toBeNull();

    act(() => { tabBtns[2].click(); });
    await flushPromises();
    expect(apiMocks.previewPrompt).toHaveBeenCalledWith('chat-1');
    expect(container.textContent).toContain('茶馆设定');

    act(() => { root.unmount(); });
  });
});
