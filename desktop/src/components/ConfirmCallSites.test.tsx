import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const apiMocks = vi.hoisted(() => ({
  listCards: vi.fn(),
  readCard: vi.fn(),
  deleteCard: vi.fn(),
  cardCover: vi.fn(),
  listChats: vi.fn(),
  deleteChat: vi.fn(),
  listMessages: vi.fn(),
  saveUserMessage: vi.fn(),
  generate: vi.fn(),
  listIllustrations: vi.fn(),
  illustrationData: vi.fn(),
  deleteIllustration: vi.fn(),
  deleteAfter: vi.fn(),
  forkChat: vi.fn(),
  listProfiles: vi.fn(),
  deleteProfile: vi.fn(),
  profileKeyPresent: vi.fn(),
  mediaKeyPresent: vi.fn(),
  settingsBundle: vi.fn(),
  settingSet: vi.fn(),
  getMemory: vi.fn(),
  renderFloors: vi.fn(),
  webSearchConfig: vi.fn(),
  listPresets: vi.fn(),
  presetDetail: vi.fn(),
  selectPreset: vi.fn(),
  togglePresetItem: vi.fn(),
  deletePreset: vi.fn(),
  listSheets: vi.fn(),
  sheetDetail: vi.fn(),
  deleteSheets: vi.fn(),
  listStyles: vi.fn(),
  listPlugins: vi.fn(),
  listImageStyles: vi.fn(),
  listWorldbooks: vi.fn(),
  deleteWorldbook: vi.fn(),
  exportSelectedBundle: vi.fn(),
  restoreBackup: vi.fn(),
  inspectBackup: vi.fn(),
  recentChats: vi.fn(),
}));

const dialogMocks = vi.hoisted(() => ({
  open: vi.fn(),
  save: vi.fn(),
}));

vi.mock('../lib/api', () => ({
  api: apiMocks,
  onGeneration: vi.fn(async () => () => undefined),
}));

vi.mock('@tauri-apps/plugin-dialog', () => dialogMocks);

vi.mock('@tauri-apps/api/event', () => ({
  listen: vi.fn(async () => () => undefined),
}));

vi.mock('@tauri-apps/api/app', () => ({
  getVersion: vi.fn(async () => '0.2.0'),
}));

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
import { ChatView, FloorSearch } from './ChatView';
import { ExportPanel } from './ExportPanel';
import { readChatDraft, writeChatDraft } from '../lib/chatDraft';
import { WorldbookLibrary } from './WorldbookLibrary';
import { NovelExportDialog } from './NovelExportDialog';
import { SettingsCenter } from './SettingsCenter';
import { StageDrawer } from './StageDrawer';
import { Select } from './Select';
import { Stepper } from './Stepper';
import { TopBar } from './TopBar';
import { useEscapeKey } from '../lib/backStack';
import type { CardSummary, CharacterCard, ChatSummary, Illustration, Message, ModelProfile } from '../types';
import { installMiniDom } from '../test/setupDom';


const flush = async () => {
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();
  });
};

function assertConfirmCancelDefault(doc: any, expectedTitle: string) {
  const dialog = doc.querySelector('[role="alertdialog"]');
  expect(dialog).not.toBeNull();
  expect(dialog.textContent).toContain(expectedTitle);
  const cancelBtn = doc.querySelector('.confirm-cancel');
  expect(cancelBtn).not.toBeNull();
  expect(cancelBtn.getAttribute('data-default-action')).toBe('cancel');
  expect(doc.activeElement).toBe(cancelBtn);
  const actionButtons = dialog.querySelectorAll('.confirm-actions button');
  expect(actionButtons[0]).toBe(cancelBtn);
  return { dialog, cancelBtn, confirmBtn: actionButtons[1] };
}

const seedCardSummary: CardSummary = {
  id: 'card-1', name: '艾拉', creator: '作者', tags: ['奇幻'], hasCover: false,
  sourceSha256: 'abc', cardSha256: 'def', importedAt: 1, updatedAt: 1,
};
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
const seedMessages: Message[] = [
  { id: 101, chatId: 'chat-1', seq: 0, role: 'opening', content: '夜雨倾盆。', createdAt: 1, variables: null, swipes: null, swipeId: 0 },
  { id: 102, chatId: 'chat-1', seq: 1, role: 'assistant', content: '她抬起头看你。', createdAt: 2, variables: null, swipes: null, swipeId: 0 },
];
const seedProfile: ModelProfile = {
  id: 'prof-1', name: '主力正文', kind: 'openai', endpoint: 'https://api.openai.com/v1',
  model: 'gpt-4o-mini', temperature: 0.8, maxTokens: 2048, updatedAt: 1,
  serviceId: 'svc-1', serviceName: 'OpenAI',
};

describe('所有 confirm() 调用路径的隔离单测（取消默认/安全关闭 vs 确认执行）', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    dialogMocks.open.mockResolvedValue(null);
    dialogMocks.save.mockResolvedValue(null);
    apiMocks.settingsBundle.mockResolvedValue({});
    apiMocks.settingSet.mockResolvedValue(undefined);
    apiMocks.listCards.mockResolvedValue([seedCardSummary]);
    apiMocks.readCard.mockResolvedValue(seedCard);
    apiMocks.deleteCard.mockResolvedValue(undefined);
    apiMocks.cardCover.mockResolvedValue(null);
    apiMocks.listChats.mockResolvedValue([seedChat]);
    apiMocks.recentChats.mockResolvedValue([seedChat]);
    apiMocks.deleteChat.mockResolvedValue(undefined);
    apiMocks.listMessages.mockResolvedValue(seedMessages);
    apiMocks.listIllustrations.mockResolvedValue([]);
    apiMocks.illustrationData.mockResolvedValue('data:image/png;base64,AA==');
    apiMocks.deleteIllustration.mockResolvedValue(undefined);
    apiMocks.deleteAfter.mockResolvedValue(undefined);
    apiMocks.forkChat.mockResolvedValue({ ...seedChat, id: 'chat-branch', title: '分支' });
    apiMocks.listProfiles.mockResolvedValue([seedProfile]);
    apiMocks.deleteProfile.mockResolvedValue(undefined);
    apiMocks.profileKeyPresent.mockResolvedValue(true);
    apiMocks.mediaKeyPresent.mockResolvedValue(false);
    apiMocks.getMemory.mockResolvedValue({ summaries: [], options: { items: [] } });
    apiMocks.renderFloors.mockResolvedValue({});
    apiMocks.webSearchConfig.mockResolvedValue({
      enabled: false, endpoint: '', maxResults: 8, region: 'zh-CN', timeoutSecs: 20, keyPresent: false,
    });
    apiMocks.listPresets.mockResolvedValue([{ name: '默认预设', active: true, enabled: 1, total: 2, updatedAt: 1 }]);
    apiMocks.presetDetail.mockResolvedValue({
      name: '默认预设',
      prompts: [{ identifier: 'main', name: '主提示', role: 'system', content: 'hi', enabled: true, marker: false, position: 'relative', depth: 4, order: 1 }],
      sampling: { temperature: 0.8, topP: null, topK: null, frequencyPenalty: null, presencePenalty: null, maxTokens: 2048 },
      raw: {},
    });
    apiMocks.deletePreset.mockResolvedValue(undefined);
    apiMocks.listSheets.mockResolvedValue([{ name: '状态表', sheets: 1, labels: ['角色'], active: true, updatedAt: 1 }]);
    apiMocks.sheetDetail.mockResolvedValue([]);
    apiMocks.deleteSheets.mockResolvedValue(undefined);
    apiMocks.listStyles.mockResolvedValue([]);
    apiMocks.listPlugins.mockResolvedValue([]);
    apiMocks.listImageStyles.mockResolvedValue([]);
    apiMocks.listWorldbooks.mockResolvedValue([{ name: 'lore', entries: 2, updatedAt: 1 }]);
    apiMocks.deleteWorldbook.mockResolvedValue(undefined);
    apiMocks.exportSelectedBundle.mockResolvedValue({ entries: 3, bytes: 2048 });
    apiMocks.restoreBackup.mockResolvedValue(undefined);
    apiMocks.inspectBackup.mockResolvedValue({ selection: null, cards: 1, chats: 2, messages: 3, replacedChats: 0 });
  });

  afterEach(() => {
    writeChatDraft(seedChat.id, '');
    writeChatDraft('chat-other', '');
    vi.useRealTimers();
    delete (globalThis as any).window;
    delete (globalThis as any).document;
  });

  it('保留未保存草稿，切换对话独立恢复，重试只生成回复', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const otherChat = { ...seedChat, id: 'chat-other', title: '另一局' };
    const saved: Message = { ...seedMessages[1], id: 103, seq: 2, role: 'user', content: '我推门进屋。' };
    const reply: Message = { ...seedMessages[1], id: 104, seq: 3 };
    apiMocks.listChats.mockResolvedValue([seedChat, otherChat]);
    apiMocks.saveUserMessage.mockRejectedValueOnce(new Error('disk write failed')).mockImplementationOnce(async () => {
      apiMocks.listMessages.mockResolvedValue([...seedMessages, saved]);
      return saved;
    });
    apiMocks.generate.mockRejectedValueOnce(new Error('offline')).mockImplementationOnce(async () => {
      apiMocks.listMessages.mockResolvedValue([...seedMessages, saved, reply]);
      return reply;
    });
    writeChatDraft(seedChat.id, saved.content);
    writeChatDraft(otherChat.id, '另一局的草稿');
    act(() => { root.render(<App />); });
    await flush();
    act(() => { container.querySelector('.card-main').click(); });
    await flush();
    // 桌面端四分区：对话列表在「对话」分区，选卡后切到该分区再挑对话。
    act(() => { (container.querySelector('[data-testid="parink-sidebar-nav-chats"]') as HTMLElement).click(); });
    await flush();
    const selectChat = async (index: number) => {
      act(() => { container.querySelectorAll('.chat-list .card-main')[index].click(); });
      await flush();
    };
    await selectChat(0);
    expect(container.querySelector('.composer textarea').value).toBe(saved.content);
    expect(container.querySelector('.composer').textContent).not.toContain('联网');
    expect(apiMocks.webSearchConfig).not.toHaveBeenCalled();
    await selectChat(1);
    expect(container.querySelector('.composer textarea').value).toBe('另一局的草稿');
    await selectChat(0);
    act(() => { container.querySelector('.send-button').click(); });
    await flush();
    expect(readChatDraft(seedChat.id)).toBe(saved.content);
    expect(apiMocks.generate).not.toHaveBeenCalled();

    act(() => { container.querySelector('.send-button').click(); });
    await flush();
    expect(readChatDraft(seedChat.id)).toBe('');
    expect(container.querySelector('#message-103').textContent).toContain(saved.content);
    act(() => { container.querySelector('.composer-dice-note button').click(); });
    await flush();
    expect(apiMocks.saveUserMessage).toHaveBeenCalledTimes(2);
    expect(apiMocks.generate.mock.calls).toEqual([
      [seedChat.id, seedProfile.id, saved.id, undefined, undefined],
      [seedChat.id, seedProfile.id, saved.id, undefined, undefined],
    ]);
    expect(container.querySelector('#message-104')).not.toBeNull();
    expect(container.querySelector('.composer-dice-note button')).toBeNull();
    act(() => { root.unmount(); });
  });

  it('正文搜索区分等待、失败和无结果，并忽略被新关键词取代的请求', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    let finishOld!: (matches: Message[]) => void;
    const onSearch = vi.fn()
      .mockImplementationOnce(() => new Promise<Message[]>((resolve) => { finishOld = resolve; }))
      .mockRejectedValueOnce(new Error('search failed'))
      .mockResolvedValueOnce([])
      .mockResolvedValueOnce([seedMessages[0]]);
    const onJump = vi.fn(async () => undefined);
    act(() => root.render(<FloorSearch onSearch={onSearch} onJump={onJump} onClose={() => undefined} />));
    const field = container.querySelector('input');
    const form = container.querySelector('form');
    const edit = (value: string) => {
      const key = Object.keys(field).find((key) => key.startsWith('__reactProps$'))!;
      act(() => { field[key].onChange({ target: { value } }); });
    };
    const submit = async () => {
      act(() => { form.dispatchEvent({ type: 'submit', bubbles: true }); });
      await flush();
    };
    edit('旧词');
    await submit();
    expect(container.querySelector('.search-summary').textContent).toContain('正在搜索');
    edit('不存在');
    await submit();
    expect(container.querySelector('.search-summary').textContent).toContain('搜索失败');
    await submit();
    expect(container.querySelector('.search-summary').textContent).toContain('没有找到');
    await act(async () => finishOld([seedMessages[1]]));
    expect(container.querySelector('.search-results button')).toBeNull();
    edit('夜雨');
    await submit();
    expect(container.querySelector('.search-results mark').textContent).toBe('夜雨');
    act(() => { container.querySelector('.search-results button').click(); });
    expect(onJump).toHaveBeenCalledWith(seedMessages[0]);
    act(() => root.unmount());
  });

  it('1-3. App: deleteCard、deleteAfter 与 forkFrom confirm() 路径', async () => {
    const { doc, win, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    act(() => { root.render(<App />); });
    await flush();

    // 先选中角色卡和对话以渲染消息操作菜单
    const cardBtn = container.querySelector('.card-main');
    act(() => { cardBtn.click(); });
    await flush();
    act(() => { (container.querySelector('[data-testid="parink-sidebar-nav-chats"]') as HTMLElement).click(); });
    await flush();
    const chatBtn = container.querySelector('.chat-list .card-main');
    act(() => { chatBtn.click(); });
    await flush();

    // Path 2: App.deleteAfter
    const moreBtn = container.querySelector('#message-102 button[aria-label="更多操作"]');
    expect(moreBtn).not.toBeNull();
    act(() => { moreBtn.click(); });
    const deleteAfterBtn = container.querySelectorAll('.actions-menu-item').find((b: any) => b.textContent.includes('删除后续'));
    act(() => { deleteAfterBtn.click(); });
    assertConfirmCancelDefault(doc, '删除后续楼层');
    act(() => { doc.querySelector('.confirm-cancel').click(); });
    await flush();
    expect(apiMocks.deleteAfter).not.toHaveBeenCalled();

    act(() => { container.querySelector('#message-102 button[aria-label="更多操作"]').click(); });
    act(() => { container.querySelectorAll('.actions-menu-item').find((b: any) => b.textContent.includes('删除后续')).click(); });
    const confirmDeleteAfter = assertConfirmCancelDefault(doc, '删除后续楼层').confirmBtn;
    act(() => { confirmDeleteAfter.click(); });
    await flush();
    expect(apiMocks.deleteAfter).toHaveBeenCalledWith('chat-1', 1);

    // Path 3: App.forkFrom
    act(() => { container.querySelector('#message-102 button[aria-label="更多操作"]').click(); });
    act(() => { container.querySelectorAll('.actions-menu-item').find((b: any) => b.textContent.includes('创建分支')).click(); });
    const { dialog: forkDialog } = assertConfirmCancelDefault(doc, '创建分支');
    act(() => {
      forkDialog.dispatchEvent({ type: 'pointerdown', target: forkDialog, clientX: 10, clientY: 10 });
      forkDialog.dispatchEvent({ type: 'pointerup', target: forkDialog, clientX: 10, clientY: 10 });
    });
    await flush();
    expect(apiMocks.forkChat).not.toHaveBeenCalled();

    act(() => { container.querySelector('#message-102 button[aria-label="更多操作"]').click(); });
    act(() => { container.querySelectorAll('.actions-menu-item').find((b: any) => b.textContent.includes('创建分支')).click(); });
    const confirmFork = assertConfirmCancelDefault(doc, '创建分支').confirmBtn;
    act(() => { confirmFork.click(); });
    await flush();
    expect(apiMocks.forkChat).toHaveBeenCalledWith('chat-1', 1);

    // Path 1: App.deleteCard（回到「角色卡」分区）
    act(() => { (container.querySelector('[data-testid="parink-sidebar-nav-cards"]') as HTMLElement).click(); });
    await flush();
    const deleteCardBtn = container.querySelector('[title="删除角色卡及其对话"]');
    act(() => { deleteCardBtn.click(); });
    assertConfirmCancelDefault(doc, '删除角色卡');
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await flush();
    expect(apiMocks.deleteCard).not.toHaveBeenCalled();

    act(() => { container.querySelector('[title="删除角色卡及其对话"]').click(); });
    const confirmDeleteCard = assertConfirmCancelDefault(doc, '删除角色卡').confirmBtn;
    act(() => { confirmDeleteCard.click(); });
    await flush();
    expect(apiMocks.deleteCard).toHaveBeenCalledWith('card-1');

    act(() => { root.unmount(); });
  });

  it('4. Sidebar: removeChat confirm() 路径', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onCurrentChatDeleted = vi.fn();

    act(() => {
      root.render(
        <ConfirmProvider>
          <Sidebar
            cards={[seedCardSummary]}
            covers={{}}
            chats={[seedChat]}
            selectedCardId="card-1"
            currentChatId="chat-1"
            onSelectCard={() => undefined}
            onSelectChat={() => undefined}
            onImport={async () => undefined}
            onNewChat={() => undefined}
            onDeleteCard={() => undefined}
            onEditCard={() => undefined}
            onOpenSettings={() => undefined}
            onOpenWorkbench={() => undefined}
            onOpenWorldbook={() => undefined}
            onCurrentChatDeleted={onCurrentChatDeleted}
          />
        </ConfirmProvider>,
      );
    });

    // 对话列表在「对话」分区，先切分区再删。
    act(() => { (container.querySelector('[data-testid="parink-sidebar-nav-chats"]') as HTMLElement).click(); });
    act(() => { container.querySelector('[title="删除对话及其全部消息"]').click(); });
    assertConfirmCancelDefault(doc, '删除对话');
    act(() => { doc.querySelector('.confirm-cancel').click(); });
    await flush();
    expect(apiMocks.deleteChat).not.toHaveBeenCalled();

    act(() => { container.querySelector('[title="删除对话及其全部消息"]').click(); });
    const { confirmBtn } = assertConfirmCancelDefault(doc, '删除对话');
    act(() => { confirmBtn.click(); });
    await flush();
    expect(apiMocks.deleteChat).toHaveBeenCalledWith('chat-1');
    expect(onCurrentChatDeleted).toHaveBeenCalledTimes(1);

    act(() => { root.unmount(); });
  });

  it('5. ChatView (IllustrationStrip): 删除插图 confirm() 路径', async () => {
    const { doc, win, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onDeleteIllustration = vi.fn(async () => undefined);
    const ill: Illustration = {
      id: 'ill-1', messageId: 102, floor: 1, slot: 1, slotId: '1',
      prompt: 'rainy tavern', negative: '', model: 'nai', seed: 42,
      characters: [], block: null, anchor: null, selected: true, createdAt: 1,
    };

    act(() => {
      root.render(
        <ConfirmProvider>
          <ChatView
            chat={seedChat}
            card={seedCard}
            messages={seedMessages}
            profiles={[seedProfile]}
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
            illustrations={[ill]}
            onIllustrate={async () => undefined}
            onDeleteIllustration={onDeleteIllustration}
            onSelectIllustration={async () => undefined}
            pluginDraft={null}
            onPluginDraftConsumed={() => undefined}
            reading={{ fontSize: 16, lineHeight: 1.75 }}
            onReadingChange={() => undefined}
            immersed={false}
            onToggleImmersed={() => undefined}
            galleryOpen={false}
            onGalleryClose={() => undefined}
            searchOpen={false}
            onSearchClose={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();

    const delIllBtn = container.querySelector('.illustration-actions .danger');
    act(() => { delIllBtn.click(); });
    assertConfirmCancelDefault(doc, '删除插图');
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await flush();
    expect(onDeleteIllustration).not.toHaveBeenCalled();

    act(() => { container.querySelector('.illustration-actions .danger').click(); });
    const { confirmBtn } = assertConfirmCancelDefault(doc, '删除插图');
    act(() => { confirmBtn.click(); });
    await flush();
    expect(onDeleteIllustration).toHaveBeenCalledWith(102, 'ill-1');

    act(() => { root.unmount(); });
  });

  it('6. ExportPanel: 导出所选内容 confirm() 路径', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    dialogMocks.save.mockResolvedValue('/tmp/export.zip');

    act(() => {
      root.render(
        <ConfirmProvider>
          <ExportPanel notify={() => undefined} />
        </ConfirmProvider>,
      );
    });

    // 先选中“设置”分类
    const firstOpt = container.querySelector('[role="option"]');
    act(() => { firstOpt.click(); });

    const exportBtn = container.querySelector('.backup-actions button');
    act(() => { exportBtn.click(); });
    assertConfirmCancelDefault(doc, '导出所选内容');
    act(() => { doc.querySelector('.confirm-cancel').click(); });
    await flush();
    expect(dialogMocks.save).not.toHaveBeenCalled();
    expect(apiMocks.exportSelectedBundle).not.toHaveBeenCalled();

    act(() => { container.querySelector('.backup-actions button').click(); });
    const { confirmBtn } = assertConfirmCancelDefault(doc, '导出所选内容');
    act(() => { confirmBtn.click(); });
    await flush();
    expect(dialogMocks.save).toHaveBeenCalledTimes(1);
    expect(apiMocks.exportSelectedBundle).toHaveBeenCalledWith(
      { settings: true, texts: false, illustrations: false, api: false, cards: false },
      '/tmp/export.zip',
    );

    act(() => { root.unmount(); });
  });

  it('7. WorldbookLibrary: 删除世界书 confirm() 路径', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    act(() => {
      root.render(
        <ConfirmProvider>
          <WorldbookLibrary open={true} onClose={() => undefined} notify={() => undefined} />
        </ConfirmProvider>,
      );
    });
    await flush();

    act(() => { container.querySelector('[title="删除世界书"]').click(); });
    const { dialog: wbDialog } = assertConfirmCancelDefault(doc, '删除世界书');
    act(() => {
      wbDialog.dispatchEvent({ type: 'pointerdown', target: wbDialog, clientX: 10, clientY: 10 });
      wbDialog.dispatchEvent({ type: 'pointerup', target: wbDialog, clientX: 10, clientY: 10 });
    });
    await flush();
    expect(apiMocks.deleteWorldbook).not.toHaveBeenCalled();

    act(() => { container.querySelector('[title="删除世界书"]').click(); });
    const { confirmBtn } = assertConfirmCancelDefault(doc, '删除世界书');
    act(() => { confirmBtn.click(); });
    await flush();
    expect(apiMocks.deleteWorldbook).toHaveBeenCalledWith('lore');

    act(() => { root.unmount(); });
  });

  it('SettingsCenter closes on Escape and does not leak the key to the app listener', async () => {
    const { doc, win, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    apiMocks.listPresets.mockResolvedValue([]);
    const onClose = vi.fn();
    const appBubble = vi.fn();
    win.addEventListener('keydown', appBubble);

    act(() => {
      root.render(<ConfirmProvider><SettingsCenter open profiles={[]} chatId={null} profileId=""
        onProfileChange={() => undefined} onClose={onClose}
        onSavedProfile={() => undefined} onProfilesChanged={() => undefined} notify={() => undefined}
      /></ConfirmProvider>);
    });
    await flush();

    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(appBubble).not.toHaveBeenCalled();

    win.removeEventListener('keydown', appBubble);
    act(() => { root.unmount(); });
  });

  it('SettingsCenter saves rapid edits to each of two presets sharing a prompt identifier', async () => {
    vi.useFakeTimers();
    const { doc, win, body } = installMiniDom();
    win.setTimeout = globalThis.setTimeout;
    win.clearTimeout = globalThis.clearTimeout;
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    let active = 'Alpha';
    const saved = new Map([['Alpha', false], ['Beta', false]]);
    const detail = (name: string) => ({
      name,
      prompts: [{ identifier: 'shared', name: 'Shared', role: 'system', content: '', enabled: saved.get(name), marker: false, position: 'relative', depth: 0, order: 0 }],
      sampling: {},
      raw: {},
    });
    apiMocks.listPresets.mockImplementation(async () => [...saved].map(([name, enabled]) => ({
      name, active: name === active, enabled: Number(enabled), total: 1, updatedAt: 1,
    })));
    apiMocks.presetDetail.mockImplementation(async (name: string) => detail(name));
    apiMocks.selectPreset.mockImplementation(async (name: string) => { active = name; });
    apiMocks.togglePresetItem.mockImplementation(async (name: string, _identifier: string, enabled: boolean) => {
      saved.set(name, enabled);
      return detail(name);
    });
    const render = (open: boolean) => act(() => {
      root.render(<ConfirmProvider><SettingsCenter open={open} profiles={[]} chatId={null} profileId=""
        onProfileChange={() => undefined} onClose={() => undefined}
        onSavedProfile={() => undefined} onProfilesChanged={() => undefined} notify={() => undefined}
      /></ConfirmProvider>);
    });
    const choose = async (name: string) => {
      act(() => { container.querySelectorAll('.preset-main').find((button: any) => button.textContent.startsWith(name)).click(); });
      await flush();
    };
    const toggle = () => act(() => { container.querySelector('.prompt-switch').click(); });

    try {
      render(true);
      await flush();
      act(() => { container.querySelectorAll('.settings-rail nav button').find((button: any) => button.textContent.includes('预设')).click(); });
      toggle();
      await choose('Beta');
      toggle();
      render(false);
      await flush();
      render(true);
      await flush();
      expect(container.querySelector('.prompt-switch').getAttribute('aria-checked')).toBe('true');
      await choose('Alpha');
      expect(container.querySelector('.prompt-switch').getAttribute('aria-checked')).toBe('true');
    } finally {
      act(() => { root.unmount(); });
    }
  });

  it('8-11. SettingsCenter: 删除模型、删除预设、删除表格模板、恢复全量备份 confirm() 路径', async () => {
    const { doc, win, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    act(() => {
      root.render(
        <ConfirmProvider>
          <SettingsCenter
            open={true}
            profiles={[seedProfile]}
            chatId={null}
            profileId="prof-1"
            onProfileChange={() => undefined}
            onClose={() => undefined}
            onSavedProfile={() => undefined}
            onProfilesChanged={() => undefined}
            notify={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();

    // Path 10: ModelsPanel 删除模型（先从列表点进编辑页，再点删除）
    const firstModelCard = container.querySelector('.model-overview-card');
    act(() => { firstModelCard.click(); });
    await flush();

    const delModelBtn = container.querySelectorAll('.models-subbar button').find((b: any) => b.textContent.includes('删除'));
    act(() => { delModelBtn.click(); });
    assertConfirmCancelDefault(doc, '删除模型');
    act(() => { doc.querySelector('.confirm-cancel').click(); });
    await flush();
    expect(apiMocks.deleteProfile).not.toHaveBeenCalled();

    act(() => { container.querySelectorAll('.models-subbar button').find((b: any) => b.textContent.includes('删除')).click(); });
    act(() => { assertConfirmCancelDefault(doc, '删除模型').confirmBtn.click(); });
    await flush();
    expect(apiMocks.deleteProfile).toHaveBeenCalledWith('prof-1');

    // Path 8: PresetsPanel 删除预设
    const presetsNav = container.querySelectorAll('.settings-rail nav button').find((b: any) => b.textContent.includes('预设'));
    act(() => { presetsNav.click(); });
    await flush();

    act(() => { container.querySelector('.preset-list [aria-label="删除"]').click(); });
    assertConfirmCancelDefault(doc, '删除预设');
    act(() => { doc.querySelector('.confirm-cancel').click(); });
    await flush();
    expect(apiMocks.deletePreset).not.toHaveBeenCalled();

    act(() => { container.querySelector('.preset-list [aria-label="删除"]').click(); });
    act(() => { assertConfirmCancelDefault(doc, '删除预设').confirmBtn.click(); });
    await flush();
    expect(apiMocks.deletePreset).toHaveBeenCalledWith('默认预设');

    // Path 9: SheetsPanel 删除表格模板
    const sheetsNav = container.querySelectorAll('.settings-rail nav button').find((b: any) => b.textContent.includes('表格'));
    act(() => { sheetsNav.click(); });
    await flush();

    const findSheetDelBtn = () => container.querySelectorAll('.sheet-template-actions button').find((b: any) => b.getAttribute('aria-label') === '删除 状态表');
    act(() => { findSheetDelBtn().click(); });
    assertConfirmCancelDefault(doc, '删除表格模板');
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await flush();
    expect(apiMocks.deleteSheets).not.toHaveBeenCalled();

    act(() => { findSheetDelBtn().click(); });
    act(() => { assertConfirmCancelDefault(doc, '删除表格模板').confirmBtn.click(); });
    await flush();
    expect(apiMocks.deleteSheets).toHaveBeenCalledWith('状态表');

    // Path 11: 从独立的备份与导出入口恢复备份
    const backupNav = container.querySelectorAll('.settings-rail nav button').find((b: any) => b.textContent.includes('备份与导出'));
    act(() => { backupNav.click(); });
    await flush();

    dialogMocks.open.mockResolvedValue('/tmp/full-backup.zip');
    const restoreBtn = container.querySelectorAll('.backup-section button').find((b: any) => b.textContent.includes('导入并恢复'));
    act(() => { restoreBtn.click(); });
    await flush();
    assertConfirmCancelDefault(doc, '恢复全量备份');
    act(() => { doc.querySelector('.confirm-cancel').click(); });
    await flush();
    expect(apiMocks.restoreBackup).not.toHaveBeenCalled();

    apiMocks.inspectBackup.mockResolvedValueOnce({
      selection: { texts: true, settings: false, illustrations: false, api: false, cards: false },
      cards: 0, chats: 2, messages: 3, replacedChats: 1,
    });
    act(() => { restoreBtn.click(); });
    await flush();
    const selective = assertConfirmCancelDefault(doc, '导入分项备份');
    expect(selective.dialog.textContent).toContain('1 个已有对话的消息将整段替换');
    expect(selective.dialog.textContent).toContain('不导入：角色卡');
    act(() => { selective.cancelBtn.click(); });
    await flush();
    expect(apiMocks.restoreBackup).not.toHaveBeenCalled();

    act(() => { container.querySelectorAll('.backup-section button').find((b: any) => b.textContent.includes('导入并恢复')).click(); });
    await flush();
    act(() => { assertConfirmCancelDefault(doc, '恢复全量备份').confirmBtn.click(); });
    await flush();
    expect(apiMocks.restoreBackup).toHaveBeenCalledWith('/tmp/full-backup.zip');

    act(() => { root.unmount(); });
  });

  it('12. BackupPanel: 选择性导出进行中时同步禁用全量导出与恢复按钮', async () => {
    const { doc } = installMiniDom();
    const container = doc.createElement('div');
    doc.body.appendChild(container);
    const root = createRoot(container);

    act(() => {
      root.render(
        <ConfirmProvider>
          <SettingsCenter
            open
            initialTab="backup"
            profiles={[]}
            chatId={null}
            profileId=""
            onProfileChange={() => undefined}
            onClose={() => undefined}
            onSavedProfile={() => undefined}
            onProfilesChanged={() => undefined}
            notify={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();

    let resolveSelective!: (value: { entries: number; bytes: number }) => void;
    apiMocks.exportSelectedBundle.mockReturnValueOnce(new Promise((resolve) => { resolveSelective = resolve; }));
    dialogMocks.save.mockResolvedValueOnce('/tmp/selected.zip');
    const settingsOpt = container.querySelectorAll('.backup-export-options [role="option"]').find((b: any) => b.textContent.includes('设置'));
    act(() => { settingsOpt.click(); });
    const exportSelectedBtn = container.querySelectorAll('.backup-export-options button').find((b: any) => b.textContent.includes('导出所选内容'));
    act(() => { exportSelectedBtn.click(); });
    await flush();
    act(() => { assertConfirmCancelDefault(doc, '导出所选内容').confirmBtn.click(); });
    await flush();

    const fullExportBtn = container.querySelectorAll('.backup-actions button').find((b: any) => b.textContent.includes('导出全量备份'));
    const fullRestoreBtn = container.querySelectorAll('.backup-actions button').find((b: any) => b.textContent.includes('导入并恢复'));
    expect(fullExportBtn.disabled).toBe(true);
    expect(fullRestoreBtn.disabled).toBe(true);

    resolveSelective({ entries: 2, bytes: 1024 });
    await flush();
    expect(fullExportBtn.disabled).toBe(false);
    expect(fullRestoreBtn.disabled).toBe(false);

    act(() => { root.unmount(); });
  });

  it('13. 小说导出面板：图片压缩可改、写入同一设置键，设置中心不再提供重复入口', async () => {
    const { doc } = installMiniDom();
    const container = doc.createElement('div');
    doc.body.appendChild(container);
    const root = createRoot(container);
    const switchesIn = (node: any) => Array.from(node.querySelectorAll('[role="switch"]') as any[]);
    const epubSwitchesIn = (node: any) => switchesIn(node).filter((item: any) => item.getAttribute('aria-label') === 'EPUB 导出压缩图片');

    act(() => {
      root.render(
        <ConfirmProvider>
          <SettingsCenter
            open
            initialTab="general"
            profiles={[]}
            chatId={null}
            profileId=""
            onProfileChange={() => undefined}
            onClose={() => undefined}
            onSavedProfile={() => undefined}
            onProfilesChanged={() => undefined}
            notify={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();
    expect(epubSwitchesIn(container).length).toBe(0);
    act(() => {
      const backupNav = container.querySelectorAll('.settings-rail nav button').find((b: any) => b.textContent.includes('备份与导出'));
      backupNav.click();
    });
    await flush();
    expect(epubSwitchesIn(container).length).toBe(0);
    act(() => { root.unmount(); });

    // 对话内小说导出面板：参数与导出动作在同一处。
    const onExport = vi.fn();
    const onClose = vi.fn();
    const dialogRoot = createRoot(doc.createElement('div'));
    const host = doc.createElement('div');
    doc.body.appendChild(host);
    act(() => {
      dialogRoot.render(
        <NovelExportDialog open chatTitle="夜雨酒馆" busy={false} onClose={onClose} onExport={onExport} />,
      );
    });
    await flush();
    const dialog = doc.querySelector('.novel-export-dialog');
    expect(dialog).not.toBeNull();
    expect(dialog.textContent).toContain('章节划分');
    expect(dialog.textContent).toContain('压缩图片');
    const toggle = epubSwitchesIn(dialog)[0];
    expect(toggle.getAttribute('aria-checked')).toBe('true');
    act(() => { toggle.click(); });
    await flush();
    expect(apiMocks.settingSet).toHaveBeenCalledWith('epub_compress_images', 'false');
    expect(epubSwitchesIn(dialog)[0].getAttribute('aria-checked')).toBe('false');
    act(() => {
      Array.from(dialog.querySelectorAll('.confirm-actions button') as any[]).find((b: any) => b.textContent.includes('导出')).click();
    });
    expect(onExport).toHaveBeenCalledTimes(1);
    act(() => { dialogRoot.unmount(); });
  });

  it('14. 小说导出面板：开关回读设置真值（含 trim 与缺键默认开）', async () => {
    const { doc } = installMiniDom();
    const mountAndRead = async (bundle: Record<string, string>) => {
      apiMocks.settingsBundle.mockResolvedValue(bundle);
      const host = doc.createElement('div');
      doc.body.appendChild(host);
      const root = createRoot(host);
      act(() => {
        root.render(
          <NovelExportDialog open chatTitle="夜雨酒馆" busy={false} onClose={() => undefined} onExport={() => undefined} />,
        );
      });
      await flush();
      const dialog = doc.querySelector('.novel-export-dialog');
      const toggle = (Array.from(dialog.querySelectorAll('[role="switch"]') as any[]) as any[])
        .find((node: any) => node.getAttribute('aria-label') === 'EPUB 导出压缩图片');
      const checked = toggle.getAttribute('aria-checked');
      act(() => { root.unmount(); });
      host.remove();
      return checked;
    };

    // 设置真的是「关」时不能显示成「开」：白名单漏登记会让这里恒为 true。
    expect(await mountAndRead({ epub_compress_images: 'false' })).toBe('false');
    expect(await mountAndRead({ epub_compress_images: 'true' })).toBe('true');
    // 前后带空白的脏值按后端同一判据 trim 后再判。
    expect(await mountAndRead({ epub_compress_images: ' false ' })).toBe('false');
    // 旧库 / 从没改过：与后端 unwrap_or(true) 对齐，显示「开」。
    expect(await mountAndRead({})).toBe('true');
  });

  it('15. 叠层弹窗 Esc 隔离：SettingsCenter + ConfirmDialog 叠放时 Esc 只关 ConfirmDialog', async () => {
    const { doc, win, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    apiMocks.listPresets.mockResolvedValue([
      { name: '默认预设', active: true, enabled: 1, total: 1, updatedAt: 1 },
    ]);
    apiMocks.presetDetail.mockResolvedValue({
      name: '默认预设',
      prompts: [],
      sampling: {},
      raw: {},
    });
    const onCloseSettings = vi.fn();
    const appBubble = vi.fn();
    win.addEventListener('keydown', appBubble);

    act(() => {
      root.render(
        <ConfirmProvider>
          <SettingsCenter
            open
            initialTab="presets"
            profiles={[seedProfile]}
            chatId={null}
            profileId="prof-1"
            onProfileChange={() => undefined}
            onClose={onCloseSettings}
            onSavedProfile={() => undefined}
            onProfilesChanged={() => undefined}
            notify={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();

    // 在 SettingsCenter 内触发删除预设确认弹窗
    const deletePresetBtn = container.querySelector('button[aria-label="删除"]');
    expect(deletePresetBtn).not.toBeNull();
    act(() => { deletePresetBtn.click(); });
    await flush();
    expect(doc.querySelector('dialog.confirm-dialog')).not.toBeNull();

    // 第一次 Esc：只关闭 ConfirmDialog，不关闭底层 SettingsCenter，也不穿透到 App
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await flush();
    expect(doc.querySelector('dialog.confirm-dialog')).toBeNull();
    expect(onCloseSettings).not.toHaveBeenCalled();
    expect(appBubble).not.toHaveBeenCalled();

    // 第二次 Esc：现在 SettingsCenter 位于栈顶，才关闭 SettingsCenter
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await flush();
    expect(onCloseSettings).toHaveBeenCalledTimes(1);

    win.removeEventListener('keydown', appBubble);
    act(() => { root.unmount(); });
  });

  it('16. 叠层弹窗 Esc 隔离：StageDrawer + NovelExportDialog 叠放时 Esc 只关 NovelExportDialog', async () => {
    const { doc, win, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onCloseDrawer = vi.fn();
    const onCloseExport = vi.fn();
    const appBubble = vi.fn();
    win.addEventListener('keydown', appBubble);

    const renderStacked = (exportOpen: boolean) => {
      act(() => {
        root.render(
          <ConfirmProvider>
            <StageDrawer
              open
              chat={seedChat}
              card={seedCard}
              messages={seedMessages}
              generation={null}
              profiles={[seedProfile]}
              profileId="prof-1"
              onProfileChange={() => undefined}
              memoryOptions={[]}
              onSaveVariables={async () => undefined}
              onOpenCardStudio={() => undefined}
              onOpenWorldbooks={() => undefined}
              onOpenStory={() => undefined}
              onOpenDice={() => undefined}
              onOpenSearch={() => undefined}
              onOpenGallery={() => undefined}
              onOpenPlugins={() => undefined}
              onOpenSettings={() => undefined}
              onFork={() => undefined}
              onExportChat={() => undefined}
              onExportNovel={() => undefined}
              onCardUpdated={async () => undefined}
              onDiceOutcome={() => undefined}
              onFillDraft={() => undefined}
              onClose={onCloseDrawer}
              notify={() => undefined}
            />
            <NovelExportDialog
              open={exportOpen}
              chatTitle={seedChat.title}
              busy={false}
              onClose={onCloseExport}
              onExport={() => undefined}
            />
          </ConfirmProvider>,
        );
      });
    };

    renderStacked(true);
    await flush();
    expect(doc.querySelector('dialog.novel-export-dialog')).not.toBeNull();

    // 第一次 Esc：只关闭 NovelExportDialog，不关闭 StageDrawer
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await flush();
    expect(onCloseExport).toHaveBeenCalledTimes(1);
    expect(onCloseDrawer).not.toHaveBeenCalled();
    expect(appBubble).not.toHaveBeenCalled();

    // NovelExportDialog 关闭后，第二次 Esc 关闭 StageDrawer
    renderStacked(false);
    await flush();
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await flush();
    expect(onCloseDrawer).toHaveBeenCalledTimes(1);

    win.removeEventListener('keydown', appBubble);
    act(() => { root.unmount(); });
  });

  it('17. 模态内展开的 Select 与编辑中的 Stepper：Esc 先关控件本身，不误关外层模态', async () => {
    const { doc, win, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onCloseModal = vi.fn();

    function ModalWithControls() {
      useEscapeKey(true, onCloseModal);
      return (
        <div className="test-modal">
          <Select
            value="openai"
            ariaLabel="协议"
            options={[
              { value: 'openai', label: 'OpenAI' },
              { value: 'gemini', label: 'Gemini' },
            ]}
            onChange={() => undefined}
          />
          <Stepper value={20} min={1} max={100} ariaLabel="步数" onChange={() => undefined} />
        </div>
      );
    }

    act(() => { root.render(<ModalWithControls />); });
    await flush();

    // (a) 打开 Select 下拉 -> Esc 关闭 Select 下拉，外层模态保持打开
    const trigger = container.querySelector('[role="combobox"]');
    act(() => { trigger.click(); });
    expect(trigger.getAttribute('aria-expanded')).toBe('true');
    expect(doc.querySelector('[role="listbox"]')).not.toBeNull();

    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await flush();
    expect(trigger.getAttribute('aria-expanded')).toBe('false');
    expect(doc.querySelector('[role="listbox"]')).toBeNull();
    expect(onCloseModal).not.toHaveBeenCalled();

    // (b) Stepper 聚焦输入草稿 -> Esc 撤销草稿，外层模态保持打开
    const input = container.querySelector('.stepper-input');
    act(() => { input.dispatchEvent({ type: 'focusin', bubbles: true, target: input }); });
    const protoDesc = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(input), 'value');
    act(() => {
      if (protoDesc?.set) protoDesc.set.call(input, '999');
      else input.value = '999';
      input.dispatchEvent({ type: 'input', bubbles: true, target: input });
      input.dispatchEvent({ type: 'change', bubbles: true, target: input });
    });
    expect(input.value).toBe('999');

    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await flush();
    expect(input.value).toBe('20');
    expect(onCloseModal).not.toHaveBeenCalled();

    // (c) 再次 Esc（此时无展开 Select、无编辑中 Stepper）-> 关闭外层模态
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await flush();
    expect(onCloseModal).toHaveBeenCalledTimes(1);

    act(() => { root.unmount(); });
  });

  it('18. TopBar 模型搜索输入法组词中 Enter 不提前选中模型，正常 Enter 选中', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onProfileChange = vi.fn();
    const secondProfile: ModelProfile = { ...seedProfile, id: 'prof-2', name: '备用模型', model: 'gpt-4.1' };

    act(() => {
      root.render(
        <TopBar
          chat={seedChat}
          card={seedCard}
          profiles={[seedProfile, secondProfile]}
          profileId="prof-1"
          onProfileChange={onProfileChange}
          reading={{ fontSize: 16, lineHeight: 1.7 }}
          onReadingChange={() => undefined}
          immersed={false}
          onToggleImmersed={() => undefined}
          onOpenSettings={() => undefined}
          galleryOpen={false}
          onToggleGallery={() => undefined}
          searchOpen={false}
          onToggleSearch={() => undefined}
          onOpenWorkbench={() => undefined}
          onOpenStory={() => undefined}
          onOpenDice={() => undefined}
          onFork={() => undefined}
          onExport={() => undefined}
          onExportNovel={() => undefined}
        />,
      );
    });
    await flush();

    // 打开模型选择浮层
    act(() => { container.querySelector('.model-trigger').click(); });
    const searchInput = container.querySelector('.model-search');
    expect(searchInput).not.toBeNull();

    // 中文输入法组词中按 Enter (isComposing: true / keyCode: 229) 不应选中并关闭浮层
    act(() => {
      searchInput.dispatchEvent({ type: 'keydown', key: 'Enter', isComposing: true, bubbles: true, target: searchInput });
    });
    expect(onProfileChange).not.toHaveBeenCalled();
    expect(container.querySelector('.model-popover')).not.toBeNull();

    act(() => {
      searchInput.dispatchEvent({ type: 'keydown', key: 'Enter', keyCode: 229, bubbles: true, target: searchInput });
    });
    expect(onProfileChange).not.toHaveBeenCalled();
    expect(container.querySelector('.model-popover')).not.toBeNull();

    // 正常按 Enter 选中当前高亮模型并关闭浮层
    act(() => {
      searchInput.dispatchEvent({ type: 'keydown', key: 'Enter', isComposing: false, keyCode: 13, bubbles: true, target: searchInput });
    });
    expect(onProfileChange).toHaveBeenCalledWith('prof-1');
    expect(container.querySelector('.model-popover')).toBeNull();

    act(() => { root.unmount(); });
  });

  it('19. WorldbookLibrary 挂载 useEscapeKey，桌面端按 Esc 可关闭且不穿透', async () => {
    const { doc, win, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    apiMocks.listWorldbooks.mockResolvedValue([{ name: 'lore', entries: 1, updatedAt: 1 }]);
    const onClose = vi.fn();
    const appBubble = vi.fn();
    win.addEventListener('keydown', appBubble);

    act(() => {
      root.render(
        <ConfirmProvider>
          <WorldbookLibrary open={true} onClose={onClose} notify={() => undefined} />
        </ConfirmProvider>,
      );
    });
    await flush();

    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await flush();
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(appBubble).not.toHaveBeenCalled();

    win.removeEventListener('keydown', appBubble);
    act(() => { root.unmount(); });
  });

  it('20. TopBar 最大化按钮支持在最大化与还原图标/标题之间切换', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    act(() => {
      root.render(
        <TopBar
          chat={seedChat}
          card={seedCard}
          profiles={[seedProfile]}
          profileId="prof-1"
          onProfileChange={() => undefined}
          reading={{ fontSize: 16, lineHeight: 1.7 }}
          onReadingChange={() => undefined}
          immersed={false}
          onToggleImmersed={() => undefined}
          onOpenSettings={() => undefined}
          galleryOpen={false}
          onToggleGallery={() => undefined}
          searchOpen={false}
          onToggleSearch={() => undefined}
          onOpenWorkbench={() => undefined}
          onOpenStory={() => undefined}
          onOpenDice={() => undefined}
          onFork={() => undefined}
          onExport={() => undefined}
          onExportNovel={() => undefined}
        />,
      );
    });
    await flush();

    const maxBtn = container.querySelector('[data-testid="parink-topbar-win-max"]');
    expect(maxBtn).not.toBeNull();
    expect(maxBtn.getAttribute('title')).toBe('最大化');

    act(() => { maxBtn.click(); });
    await flush();
    expect(maxBtn.getAttribute('title')).toBe('还原');

    act(() => { maxBtn.click(); });
    await flush();
    expect(maxBtn.getAttribute('title')).toBe('最大化');

    act(() => { root.unmount(); });
  });
});
