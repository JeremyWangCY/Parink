import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act } from 'react';
import { createRoot } from 'react-dom/client';

const apiMocks = vi.hoisted(() => ({
  listCards: vi.fn(),
  readCard: vi.fn(),
  cardCover: vi.fn(),
  listChats: vi.fn(),
  recentChats: vi.fn(),
  listMessages: vi.fn(),
  listIllustrations: vi.fn(),
  listWorldbooks: vi.fn(),
  writeWorldbook: vi.fn(),
  deleteWorldbook: vi.fn(),
  listProfiles: vi.fn(),
  settingsBundle: vi.fn(),
  listUiPlugins: vi.fn(),
  renderFloors: vi.fn(),
  webSearchConfig: vi.fn(),
  getMemory: vi.fn(),
  setMemorySummaries: vi.fn(),
  deleteMemorySummary: vi.fn(),
  saveMemoryOptions: vi.fn(),
  acuDiceState: vi.fn(),
  frameContext: vi.fn(),
  galleryGroups: vi.fn(),
  listStyles: vi.fn(),
  listPresets: vi.fn(),
}));

vi.mock('../lib/api', () => ({
  api: apiMocks,
  onGeneration: vi.fn(async () => () => undefined),
}));

vi.mock('@tauri-apps/plugin-dialog', () => ({ open: vi.fn(), save: vi.fn() }));
vi.mock('@tauri-apps/api/event', () => ({ listen: vi.fn(async () => () => undefined) }));
vi.mock('@tauri-apps/api/app', () => ({ getVersion: vi.fn(async () => '0.2.0') }));
vi.mock('@tauri-apps/api/window', () => ({
  getCurrentWindow: vi.fn(() => ({
    minimize: vi.fn(async () => undefined),
    toggleMaximize: vi.fn(async () => undefined),
    close: vi.fn(async () => undefined),
  })),
}));

import App from '../App';
import { ConfirmProvider } from './ConfirmDialog';
import { Sidebar } from './Sidebar';
import type { CardSummary, CharacterCard, ChatSummary, ModelProfile } from '../types';
import { installMiniDom } from '../test/setupDom';

const flush = async () => {
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();
  });
};

const seedCardSummary: CardSummary = {
  id: 'card-1', name: '艾拉', creator: '作者', tags: ['奇幻'], hasCover: false,
  sourceSha256: 'abc', cardSha256: 'def', importedAt: 1, updatedAt: 1,
};
const otherCardSummary: CardSummary = { ...seedCardSummary, id: 'card-2', name: '白塔', tags: ['都市'] };
const seedCard: CharacterCard = {
  name: '艾拉', spec: 'chara_card_v2', description: 'desc', personality: '',
  scenario: '', firstMes: '欢迎', mesExample: '', systemPrompt: '', postHistoryInstructions: '',
  creatorNotes: '', creator: '作者', characterVersion: '1', tags: ['奇幻'], alternateGreetings: [],
  book: null, extensions: {}, raw: {},
};
const seedChat: ChatSummary = {
  id: 'chat-1', cardId: 'card-1', title: '夜雨酒馆', openingId: 'primary',
  createdAt: 1, updatedAt: 1, preview: '推门', floors: 2,
};
const seedProfile: ModelProfile = {
  id: 'prof-1', name: '主力正文', kind: 'openai', endpoint: 'https://api.openai.com/v1',
  model: 'gpt-4o-mini', temperature: 0.8, maxTokens: 2048, updatedAt: 1,
  serviceId: 'svc-1', serviceName: 'OpenAI',
};

type SidebarProps = Parameters<typeof Sidebar>[0];

function sidebarProps(overrides: Partial<SidebarProps> = {}): SidebarProps {
  return {
    cards: [seedCardSummary, otherCardSummary],
    covers: {},
    chats: [seedChat],
    selectedCardId: null,
    currentChatId: null,
    onSelectCard: vi.fn(),
    onSelectChat: vi.fn(),
    onImport: vi.fn(async () => undefined),
    onImportChat: vi.fn(async () => undefined),
    onNewChat: vi.fn(),
    onDeleteCard: vi.fn(),
    onEditCard: vi.fn(),
    onOpenSettings: vi.fn(),
    onOpenWorkbench: vi.fn(),
    onOpenWorldbook: vi.fn(),
    ...overrides,
  };
}

function renderSidebar(props: SidebarProps) {
  const { doc, body } = installMiniDom();
  const container = doc.createElement('div');
  body.appendChild(container);
  const root = createRoot(container);
  act(() => { root.render(<ConfirmProvider><Sidebar {...props} /></ConfirmProvider>); });
  return { doc, container, root };
}

const tab = (container: HTMLElement, id: string) =>
  container.querySelector(`[data-testid="parink-sidebar-nav-${id}"]`) as HTMLElement;

describe('桌面端四分区侧栏（对齐移动端底栏）', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    apiMocks.recentChats.mockResolvedValue([seedChat]);
    apiMocks.listWorldbooks.mockResolvedValue([{ name: 'lore', entries: 2, updatedAt: 1 }]);
    apiMocks.listCards.mockResolvedValue([seedCardSummary, otherCardSummary]);
    apiMocks.readCard.mockResolvedValue(seedCard);
    apiMocks.cardCover.mockResolvedValue(null);
    apiMocks.listChats.mockResolvedValue([seedChat]);
    apiMocks.listMessages.mockResolvedValue([]);
    apiMocks.listIllustrations.mockResolvedValue([]);
    apiMocks.listProfiles.mockResolvedValue([seedProfile]);
    apiMocks.settingsBundle.mockResolvedValue({});
    apiMocks.getMemory.mockResolvedValue({ summaries: [], options: { items: [] } });
    apiMocks.listUiPlugins.mockResolvedValue([]);
  });

  it('四个分区 Tab 齐全，默认落在角色卡，切换后只换列表内容', async () => {
    const props = sidebarProps();
    const { container, root } = renderSidebar(props);
    await flush();

    expect(tab(container, 'chats').textContent).toContain('对话');
    expect(tab(container, 'cards').textContent).toContain('角色卡');
    expect(tab(container, 'bench').textContent).toContain('工作台');
    expect(tab(container, 'books').textContent).toContain('世界书');
    expect(tab(container, 'cards').getAttribute('aria-selected')).toBe('true');
    expect(container.querySelector('[data-testid="parink-sidebar-cards"]')).not.toBeNull();
    expect(container.querySelector('[data-testid="parink-sidebar-chats"]')).toBeNull();

    // 对话分区：跨卡最近对话列表
    act(() => { tab(container, 'chats').click(); });
    await flush();
    expect(container.querySelector('[data-testid="parink-sidebar-cards"]')).toBeNull();
    expect(container.querySelector('[data-testid="parink-sidebar-chats"]')).not.toBeNull();
    // mini-dom 的 querySelector 不认含空格的属性选择器，这里按 aria-label 过滤。
    const importChatBtn = container.querySelectorAll('button').find((btn: any) => btn.getAttribute('aria-label') === '导入 JSONL 对话');
    expect(importChatBtn).toBeDefined();

    // 工作台分区
    act(() => { tab(container, 'bench').click(); });
    await flush();
    expect(container.querySelector('[data-testid="parink-sidebar-bench"]')).not.toBeNull();
    expect(container.querySelector('[data-testid="parink-sidebar-chats"]')).toBeNull();

    // 世界书分区
    act(() => { tab(container, 'books').click(); });
    await flush();
    expect(container.querySelector('[data-testid="parink-sidebar-books"]')).not.toBeNull();
    expect(apiMocks.listWorldbooks).toHaveBeenCalled();

    act(() => root.unmount());
  });

  it('工作台分区无卡时给出空态与两个入口', async () => {
    const props = sidebarProps({ cards: [], chats: [] });
    const { container, root } = renderSidebar(props);
    await flush();

    act(() => { tab(container, 'bench').click(); });
    await flush();
    const panel = container.querySelector('[data-testid="parink-sidebar-bench"]');
    expect(panel).not.toBeNull();
    expect(panel.querySelectorAll('.card-row').length).toBe(0);
    expect(container.textContent).toContain('暂无可改造角色卡');

    const importBtn = container.querySelectorAll('button').find((btn: any) => btn.textContent.includes('导入角色卡'));
    expect(importBtn).toBeDefined();
    act(() => { importBtn?.click(); });
    expect(props.onImport).toHaveBeenCalledTimes(1);

    const goCards = container.querySelectorAll('button').find((btn: any) => btn.textContent === '去角色卡');
    act(() => { goCards?.click(); });
    expect(tab(container, 'cards').getAttribute('aria-selected')).toBe('true');

    act(() => root.unmount());
  });

  it('工作台分区点卡直接进工作台，不需要先选中卡', async () => {
    const props = sidebarProps();
    const { container, root } = renderSidebar(props);
    await flush();

    act(() => { tab(container, 'bench').click(); });
    await flush();
    const rows = container.querySelectorAll('[data-testid="parink-sidebar-bench"] .card-main');
    expect(rows.length).toBe(2);
    act(() => { rows[1].click(); });
    expect(props.onOpenWorkbench).toHaveBeenCalledWith(otherCardSummary);
    expect(props.onSelectCard).not.toHaveBeenCalled();

    act(() => root.unmount());
  });

  it('世界书分区点某本世界书直接打开那一本', async () => {
    const props = sidebarProps();
    const { container, root } = renderSidebar(props);
    await flush();

    act(() => { tab(container, 'books').click(); });
    await flush();
    const rows = container.querySelectorAll('[data-testid="parink-sidebar-books"] .card-main');
    expect(rows.length).toBe(1);
    act(() => { rows[0].click(); });
    expect(props.onOpenWorldbook).toHaveBeenCalledWith('lore');

    act(() => root.unmount());
  });

  it('外部删除角色卡或跨卡新建对话后，切回「对话」分区自动刷新跨卡 recent 且不残留幽灵行', async () => {
    const card2Chat: ChatSummary = {
      id: 'chat-2', cardId: 'card-2', title: '白塔档案', openingId: 'primary',
      createdAt: 2, updatedAt: 20, preview: '推门', floors: 1,
    };
    const card1ForkedChat: ChatSummary = {
      id: 'chat-3', cardId: 'card-1', title: '夜雨分支', openingId: 'primary',
      createdAt: 3, updatedAt: 30, preview: '分支', floors: 2,
    };
    apiMocks.recentChats.mockResolvedValueOnce([seedChat, card2Chat]);

    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    const renderWith = (overrides: Partial<SidebarProps>) => {
      act(() => {
        root.render(<ConfirmProvider><Sidebar {...sidebarProps(overrides)} /></ConfirmProvider>);
      });
    };

    // 1. 首次进入「对话」分区加载两张卡的最近对话
    renderWith({ section: 'chats', cards: [seedCardSummary, otherCardSummary], chats: [seedChat] });
    await flush();
    expect(apiMocks.recentChats).toHaveBeenCalledTimes(1);
    expect(container.textContent).toContain('夜雨酒馆');
    expect(container.textContent).toContain('白塔档案');

    // 2. 切到「角色卡」分区并外部删除 card-2，再切回「对话」分区：白塔档案必须消失，不得残留幽灵行
    renderWith({ section: 'cards', cards: [seedCardSummary], chats: [seedChat] });
    await flush();
    apiMocks.recentChats.mockResolvedValueOnce([seedChat]);
    renderWith({ section: 'chats', cards: [seedCardSummary], chats: [seedChat] });
    await flush();
    expect(apiMocks.recentChats).toHaveBeenCalledTimes(2);
    expect(container.textContent).toContain('夜雨酒馆');
    expect(container.textContent).not.toContain('白塔档案');

    // 3. 在 card-1 外部新建/分支 chat-3 后切换 currentChatId 与选中卡，切回「对话」分区应重新拉取并显示 chat-3
    apiMocks.recentChats.mockResolvedValueOnce([card1ForkedChat, seedChat]);
    renderWith({
      section: 'chats',
      cards: [seedCardSummary, otherCardSummary],
      selectedCardId: 'card-2',
      currentChatId: 'chat-3',
      chats: [],
    });
    await flush();
    expect(apiMocks.recentChats).toHaveBeenCalledTimes(3);
    expect(container.textContent).toContain('夜雨分支');

    act(() => root.unmount());
  });
});

describe('桌面端四分区侧栏：切分区不动当前对话', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    apiMocks.recentChats.mockResolvedValue([seedChat]);
    apiMocks.listCards.mockResolvedValue([seedCardSummary, otherCardSummary]);
    apiMocks.readCard.mockResolvedValue(seedCard);
    apiMocks.cardCover.mockResolvedValue(null);
    apiMocks.listChats.mockResolvedValue([seedChat]);
    apiMocks.listMessages.mockResolvedValue([
      { id: 101, chatId: 'chat-1', seq: 0, role: 'opening', content: '夜雨倾盆。', createdAt: 1, variables: null, swipes: null, swipeId: 0 },
      { id: 102, chatId: 'chat-1', seq: 1, role: 'assistant', content: '她抬起头看你。', createdAt: 2, variables: null, swipes: null, swipeId: 0 },
    ]);
    apiMocks.listIllustrations.mockResolvedValue([]);
    apiMocks.listProfiles.mockResolvedValue([seedProfile]);
    apiMocks.settingsBundle.mockResolvedValue({});
    apiMocks.getMemory.mockResolvedValue({ summaries: [], options: { items: [] } });
    apiMocks.listUiPlugins.mockResolvedValue([]);
    apiMocks.listWorldbooks.mockResolvedValue([]);
    apiMocks.renderFloors.mockResolvedValue({});
    apiMocks.webSearchConfig.mockResolvedValue({ enabled: false, endpoint: '', maxResults: 8, region: 'zh-CN', timeoutSecs: 20, keyPresent: false });
    apiMocks.acuDiceState.mockResolvedValue(null);
    apiMocks.frameContext.mockResolvedValue(null);
    apiMocks.galleryGroups.mockResolvedValue([]);
    apiMocks.listStyles.mockResolvedValue([]);
    apiMocks.listPresets.mockResolvedValue([]);
  });

  afterEach(() => {
    vi.clearAllMocks();
  });

  it('切分区时主区跟着换，切回对话正文不丢', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    act(() => { root.render(<App />); });
    await flush();

    act(() => { container.querySelector('.card-main').click(); });
    await flush();
    act(() => { tab(container, 'chats').click(); });
    await flush();
    act(() => { container.querySelector('.chat-list .card-main').click(); });
    await flush();
    expect(container.textContent).toContain('夜雨倾盆。');

    // 工作台 / 世界书：主区必须换成分区入口页，对话不再留在画布上（走查 P1-1）
    for (const section of ['bench', 'books']) {
      act(() => { tab(container, section).click(); });
      await flush();
      expect(container.querySelector('.zone-home')).not.toBeNull();
      expect(container.querySelector('.composer textarea')).toBeNull();
    }

    // 切回对话：对话仍在，正文和输入框都回来
    act(() => { tab(container, 'chats').click(); });
    await flush();
    expect(container.querySelector('.composer textarea')).not.toBeNull();
    expect(container.textContent).toContain('夜雨倾盆。');

    act(() => root.unmount());
  });
});
