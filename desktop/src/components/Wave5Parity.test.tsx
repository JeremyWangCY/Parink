import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const apiMocks = vi.hoisted(() => ({
  renderFloors: vi.fn(async () => ({})),
  webSearchConfig: vi.fn(async () => ({ enabled: false })),
  usageStats: vi.fn(),
  previewPrompt: vi.fn(),
  readCard: vi.fn(),
  updateCardBook: vi.fn(async () => undefined),
  runPluginPanel: vi.fn(),
  illustrationData: vi.fn(async (_c: string, id: string) => `data:image/png;base64,${id}`),
  listProfiles: vi.fn(async () => []),
  listSheets: vi.fn(async () => []),
  getTableData: vi.fn(async () => ({})),
  getMemory: vi.fn(async () => ({ summaries: [], tables: [], options: null, script: [] })),
}));

vi.mock('../lib/api', () => ({
  api: apiMocks,
}));

vi.mock('@tauri-apps/api/window', () => ({
  getCurrentWindow: () => ({ minimize: vi.fn(), toggleMaximize: vi.fn(), close: vi.fn() }),
}));

import { ConfirmProvider } from './ConfirmDialog';
import { Inspector } from './Inspector';
import { PluginSheet } from './PluginSheet';
import { ChatView } from './ChatView';
import { TopBar } from './TopBar';
import type { CharacterCard, ChatSummary, Illustration, Message, ModelProfile } from '../types';
import { installMiniDom } from '../test/setupDom';


const flush = async () => {
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();
  });
};

const card: CharacterCard = {
  raw: {},
  name: '艾拉', spec: 'chara_card_v2', description: 'desc', personality: '',
  scenario: '', firstMes: '欢迎来到雨夜', mesExample: '', systemPrompt: '', postHistoryInstructions: '',
  creatorNotes: '', creator: '作者', characterVersion: '1.0', tags: [], alternateGreetings: [], extensions: {},
  book: {
    name: '设定集',
    scanDepth: 2,
    tokenBudget: 0,
    recursive: false,
    entries: [
      { id: 1, comment: '常驻背景', keys: [], secondaryKeys: [], content: '背景内容', enabled: true, constant: true, selective: false, insertionOrder: 100, position: 'before_char', raw: { uid: 1, comment: '常驻背景', enabled: true, disable: false } },
      { id: 2, comment: '关闭条目', keys: ['旧事'], secondaryKeys: [], content: '内容', enabled: false, constant: false, selective: false, insertionOrder: 90, position: 'before_char', raw: { uid: 2, comment: '关闭条目', enabled: false, disable: true } },
    ],
  },
};

const chat: ChatSummary = {
  id: 'chat-1', cardId: 'card-1', title: '测试对话', openingId: 'primary', preview: '', createdAt: 1, updatedAt: 1, floors: 2,
};

const messages: Message[] = [
  { id: 1, chatId: 'chat-1', seq: 0, role: 'assistant', content: '你好 世界', createdAt: 1, variables: null, swipes: null, swipeId: 0 },
  { id: 2, chatId: 'chat-1', seq: 1, role: 'user', content: '早 安!', createdAt: 2, variables: null, swipes: null, swipeId: 0 },
];

const profile: ModelProfile = {
  id: 'prof-1', name: 'DeepSeek', kind: 'openai', endpoint: 'https://api.deepseek.com',
  model: 'deepseek-chat', temperature: 0.7, maxTokens: 2048, updatedAt: 1,
};

describe('Wave 5 Kotlin->Rust Final Parity', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('Inspector run tab renders cost estimate, cache hit %, first token, and stage bar; prompt tab toggles worldbook entries', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    apiMocks.usageStats.mockResolvedValue({
      totals: { inputTokens: 1_000_000, cachedTokens: 500_000, outputTokens: 100_000, calls: 2, millis: 4000, toolCalls: 1 },
      rounds: [
        { at: 1, chatId: 'chat-1', stage: 'plan', model: 'gpt-4o-mini', inputTokens: 400_000, cachedTokens: 100_000, outputTokens: 50_000, millis: 1000, firstTokenMillis: 200, toolCalls: 1 },
        { at: 2, chatId: 'chat-1', stage: 'write', model: 'deepseek-chat', inputTokens: 600_000, cachedTokens: 400_000, outputTokens: 50_000, millis: 3000, firstTokenMillis: 400, toolCalls: 0 },
      ],
    });
    apiMocks.previewPrompt.mockResolvedValue({
      messages: [{ role: 'system', content: 'sys' }],
      tokens: 42,
      activatedWorldBook: ['常驻背景'],
      userChars: 3,
      assistantChars: 4,
      worldBookEntries: [
        { index: 0, uid: 1, comment: '常驻背景', keys: [], enabled: true, constant: true, activated: true },
        { index: 1, uid: 2, comment: '关闭条目', keys: ['旧事'], enabled: false, constant: false, activated: false },
      ],
    });
    apiMocks.readCard.mockResolvedValue(card);

    act(() => {
      root.render(
        <Inspector
          chat={chat}
          card={card}
          messages={messages}
          generation={null}
          onSaveVariables={async () => undefined}
          onOpenCardStudio={() => undefined}
          onOpenWorldbooks={() => undefined}
        />,
      );
    });
    await flush();

    // 运行与用量：从顶栏溢出菜单以浮层打开，不占检查器标签
    const renderDialog = (view: 'run' | 'prompt') => {
      act(() => {
        root.render(
          <Inspector
            dialogView={view}
            onCloseDialog={() => undefined}
            chat={chat}
            card={card}
            messages={messages}
            generation={null}
            onSaveVariables={async () => undefined}
            onOpenCardStudio={() => undefined}
            onOpenWorldbooks={() => undefined}
          />,
        );
      });
    };
    renderDialog('run');
    await flush();
    expect(container.querySelector('[role="dialog"]')).not.toBeNull();
    expect(container.textContent).toContain('命中 50%');
    expect(container.textContent).toContain('300ms');
    expect(container.textContent).toContain('约 $');
    expect(container.querySelector('.usage-stage-bar')).not.toBeNull();
    expect(container.textContent).toContain('构思 25%');
    expect(container.textContent).toContain('正文 75%');

    // 最终提示词：只读查看 + 世界书命中状态 + 跳转世界书管理（不在此放开关）
    const onOpenWorldbooks = vi.fn();
    act(() => {
      root.render(
        <Inspector
          dialogView="prompt"
          onCloseDialog={() => undefined}
          chat={chat}
          card={card}
          messages={messages}
          generation={null}
          onSaveVariables={async () => undefined}
          onOpenCardStudio={() => undefined}
          onOpenWorldbooks={onOpenWorldbooks}
        />,
      );
    });
    await flush();
    expect(container.querySelector('[role="dialog"]')).not.toBeNull();
    expect(container.textContent).toContain('玩家 3 字 · 助手 4 字');
    expect(container.textContent).toContain('已激活');
    expect(container.querySelectorAll('.wb-entry-row button').length).toBe(0);
    const gotoWbBtn = container.querySelector('.wb-goto-btn');
    expect(gotoWbBtn).not.toBeNull();
    act(() => { (gotoWbBtn as any).click(); });
    expect(onOpenWorldbooks).toHaveBeenCalledTimes(1);

    act(() => { root.unmount(); });
  });

  it('PluginSheet renders recursive PanelNodes and submits values + action to runPluginPanel', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    apiMocks.runPluginPanel.mockResolvedValue([
      { type: 'text', text: '面板标题', style: 'title' },
      {
        type: 'row',
        children: [
          { type: 'toggle', id: 'autoRoll', label: '自动检定', value: false },
          { type: 'select', id: 'tone', label: '语气', options: ['冷静', '热烈'], value: '冷静' },
        ],
      },
      { type: 'divider' },
      { type: 'button', id: 'apply', label: '执行插件' },
    ]);

    act(() => {
      root.render(
        <PluginSheet
          open
          chatId="chat-1"
          profileId="prof-1"
          plugins={[{ kind: 'plugin', id: 'ui-helper', name: '助手插件', updatedAt: 1 }]}
          onClose={() => undefined}
        />,
      );
    });
    await flush();

    expect(apiMocks.runPluginPanel).toHaveBeenCalledWith('ui-helper', 'chat-1', null, {}, 'prof-1');
    expect(container.textContent).toContain('面板标题');
    const toggle = container.querySelector('[aria-label="自动检定"]');
    act(() => { toggle.click(); });
    const execBtn = container.querySelectorAll('button').find((b: any) => b.textContent === '执行插件');
    act(() => { execBtn.click(); });
    await flush();

    expect(apiMocks.runPluginPanel).toHaveBeenLastCalledWith(
      'ui-helper',
      'chat-1',
      'apply',
      { autoRoll: true },
      'prof-1',
    );

    act(() => { root.unmount(); });
  });

  it('ChatView IllustrationDrawer supports slot switching, select, reroll, delete with ConfirmDialog; TopBar toggles serif font', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    const onSelectIllustration = vi.fn(async () => undefined);
    const onRerollIllustration = vi.fn(async () => undefined);
    const onDeleteIllustration = vi.fn(async () => undefined);
    const onReadingChange = vi.fn();

    const illustrations: Illustration[] = [
      { id: 'ill-1', prompt: 'p1', negative: '', model: 'nai', slot: 0, createdAt: 1, seed: null, characters: [], block: null, anchor: null, slotId: 'slot-1', selected: false, messageId: 1, floor: 0 },
      { id: 'ill-2', prompt: 'p2', negative: '', model: 'nai', slot: 0, createdAt: 2, seed: null, characters: [], block: null, anchor: null, slotId: 'slot-1', selected: true, messageId: 1, floor: 0 },
    ];

    act(() => {
      root.render(
        <ConfirmProvider>
          <TopBar
            chat={chat}
            card={card}
            profiles={[profile]}
            profileId="prof-1"
            onProfileChange={() => undefined}
            reading={{ fontSize: 16, lineHeight: 1.75, serif: false }}
            onReadingChange={onReadingChange}
            immersed={false}
            onToggleImmersed={() => undefined}
            onOpenSettings={() => undefined}
            galleryOpen
            onToggleGallery={() => undefined}
            searchOpen={false}
            onToggleSearch={() => undefined}
            onOpenWorkbench={() => undefined}
            onOpenStory={() => undefined}
            onOpenDice={() => undefined}
            hasUiPlugins
            onOpenPlugins={() => undefined}
            onFork={() => undefined}
            onExport={() => undefined}
            onExportNovel={() => undefined}
          />
          <ChatView
            chat={chat}
            card={card}
            messages={messages}
            profiles={[profile]}
            profileId="prof-1"
            onProfileChange={() => undefined}
            generation={null}
            busy={false}
            regeneratingId={null}
            onSend={async () => undefined}
            onStop={async () => undefined}
            onRegenerate={async () => undefined}
            onSwipe={async () => undefined}
            onLoadOlder={async () => undefined}
            onFork={async () => undefined}
            onExport={async () => undefined}
            onExportNovel={async () => undefined}
            settingsOpen={false}
            onSearch={async () => []}
            onOpenWorkbench={() => undefined}
            onOpenStory={() => undefined}
            onOpenDice={() => undefined}
            onReview={() => undefined}
            onEditMessage={async () => undefined}
            onDeleteAfter={async () => undefined}
            onForkFrom={async () => undefined}
            memoryOptions={[]}
            illustrations={illustrations}
            onIllustrate={async () => undefined}
            onRerollIllustration={onRerollIllustration}
            onDeleteIllustration={onDeleteIllustration}
            onSelectIllustration={onSelectIllustration}
            pluginDraft={null}
            onPluginDraftConsumed={() => undefined}
            reading={{ fontSize: 18, lineHeight: 1.9, serif: true }}
            onReadingChange={onReadingChange}
            immersed={false}
            onToggleImmersed={() => undefined}
            galleryOpen
            onGalleryClose={() => undefined}
            searchOpen={false}
            onSearchClose={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();

    // 验证宋体字体 CSS 变量下发到 chat-workspace
    const workspace = container.querySelector('.chat-workspace');
    expect(workspace.style.getPropertyValue('--reading-font-family')).toContain('Serif');

    // 打开 TopBar 阅读排版，点击「宋体排版」开关
    const readingBtn = container.querySelector('[aria-label="阅读排版"]') ?? container.querySelector('[title="阅读排版"]');
    act(() => { readingBtn.click(); });
    const serifSwitch = container.querySelector('[aria-label="宋体排版"]');
    act(() => { serifSwitch.click(); });
    expect(onReadingChange).toHaveBeenCalledWith({ fontSize: 16, lineHeight: 1.75, serif: true });

    // 验证 IllustrationDrawer 版本切换 + 重画 + 设当前 + 删除确认
    expect(container.textContent).toContain('第 2 / 2 版');
    const prevBtn = container.querySelector('[aria-label="上一版插图"]');
    act(() => { prevBtn.click(); });
    expect(container.textContent).toContain('第 1 / 2 版');

    const pickBtn = container.querySelectorAll('.drawer-actions button').find((b: any) => b.textContent.includes('用这张'));
    act(() => { pickBtn.click(); });
    await flush();
    expect(onSelectIllustration).toHaveBeenCalledWith(1, 'ill-1');

    const rerollBtn = container.querySelectorAll('.drawer-actions button').find((b: any) => b.textContent.includes('重画'));
    act(() => { rerollBtn.click(); });
    await flush();
    expect(onRerollIllustration).toHaveBeenCalledWith(1, 'ill-1');

    const delBtn = container.querySelectorAll('.drawer-actions button').find((b: any) => b.textContent.includes('删除'));
    act(() => { delBtn.click(); });
    await flush();
    const confirmBtn = doc.body.querySelectorAll('button').find((b: any) => b.textContent.includes('确认删除'));
    act(() => { confirmBtn.click(); });
    await flush();
    expect(onDeleteIllustration).toHaveBeenCalledWith(1, 'ill-1');

    act(() => { root.unmount(); });
  });
});
