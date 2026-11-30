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
import { SettingsCenter } from './SettingsCenter';
import type { CardSummary, CharacterCard, ChatSummary, Illustration, Message, ModelProfile } from '../types';

function installMiniDom() {
  const docListeners = new Map<string, Set<EventListener>>();
  const winListeners = new Map<string, Map<boolean, Set<EventListener>>>();

  const matchesSingle = (node: any, token: string): boolean => {
    if (!node || node.nodeType !== 1) return false;
    let rest = token;
    const tagMatch = rest.match(/^[a-zA-Z0-9_-]+/);
    if (tagMatch) {
      if (node.tagName !== tagMatch[0].toUpperCase()) return false;
      rest = rest.slice(tagMatch[0].length);
    }
    while (rest.length > 0) {
      if (rest.startsWith('.')) {
        const m = rest.match(/^\.([a-zA-Z0-9_-]+)/);
        if (!m) return false;
        const classes = (node.getAttribute?.('class') ?? '').split(/\s+/).filter(Boolean);
        if (!classes.includes(m[1])) return false;
        rest = rest.slice(m[0].length);
      } else if (rest.startsWith('[')) {
        const m = rest.match(/^\[([a-zA-Z0-9_-]+)="([^"]*)"\]/);
        if (!m) return false;
        if (node.getAttribute?.(m[1]) !== m[2]) return false;
        rest = rest.slice(m[0].length);
      } else if (rest.startsWith('#')) {
        const m = rest.match(/^#([a-zA-Z0-9_-]+)/);
        if (!m) return false;
        if (node.getAttribute?.('id') !== m[1]) return false;
        rest = rest.slice(m[0].length);
      } else {
        return false;
      }
    }
    return true;
  };

  const createNode = (tagName: string): any => {
    const children: any[] = [];
    const attrs = new Map<string, string>();
    const elListeners = new Map<string, Set<(ev: any) => void>>();
    const el: any = {
      nodeType: 1,
      tagName: tagName.toUpperCase(),
      nodeName: tagName.toUpperCase(),
      children,
      childNodes: children,
      parentNode: null,
      style: { setProperty() {}, removeProperty() {} },
      ownerDocument: null as any,
      value: '',
      get id() { return attrs.get('id') ?? ''; },
      set id(v: string) { attrs.set('id', String(v)); },
      get className() { return attrs.get('class') ?? ''; },
      set className(v: string) { attrs.set('class', String(v)); },
      get disabled() { return attrs.has('disabled'); },
      set disabled(v: boolean) {
        if (v) attrs.set('disabled', '');
        else attrs.delete('disabled');
      },
      get textContent(): string {
        return children.map((c) => (c.nodeType === 3 ? c.nodeValue : c.textContent) ?? '').join('');
      },
      set textContent(v: string) {
        children.length = 0;
        if (v) children.push(doc.createTextNode(String(v)));
      },
      get firstChild() { return children[0] ?? null; },
      get lastChild() { return children[children.length - 1] ?? null; },
      get nextSibling() {
        if (!this.parentNode) return null;
        const idx = this.parentNode.children.indexOf(this);
        return idx >= 0 ? this.parentNode.children[idx + 1] ?? null : null;
      },
      setAttribute(name: string, value: string) { attrs.set(name, String(value)); },
      getAttribute(name: string) { return attrs.get(name) ?? null; },
      removeAttribute(name: string) { attrs.delete(name); },
      hasAttribute(name: string) { return attrs.has(name); },
      appendChild(child: any) {
        child.parentNode = this;
        children.push(child);
        return child;
      },
      insertBefore(child: any, ref: any) {
        child.parentNode = this;
        const idx = ref ? children.indexOf(ref) : -1;
        if (idx >= 0) children.splice(idx, 0, child);
        else children.push(child);
        return child;
      },
      removeChild(child: any) {
        const idx = children.indexOf(child);
        if (idx >= 0) children.splice(idx, 1);
        child.parentNode = null;
        return child;
      },
      contains(target: any): boolean {
        if (!target) return false;
        if (target === this) return true;
        return children.some((c) => c.contains?.(target));
      },
      addEventListener(type: string, fn: any) {
        if (!elListeners.has(type)) elListeners.set(type, new Set());
        elListeners.get(type)!.add(fn);
      },
      removeEventListener(type: string, fn: any) {
        elListeners.get(type)?.delete(fn);
      },
      dispatchEvent(ev: any) {
        ev.target = ev.target ?? this;
        ev.currentTarget = this;
        ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true; });
        ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true; });
        ev.composedPath = () => {
          const path: any[] = [];
          let cur: any = this;
          while (cur) { path.push(cur); cur = cur.parentNode; }
          path.push(doc, win);
          return path;
        };
        let cur: any = this;
        while (cur && !ev.cancelBubble) {
          ev.currentTarget = cur;
          cur.__listeners?.get(ev.type)?.forEach((fn: any) => fn(ev));
          cur = cur.parentNode;
        }
        return !ev.defaultPrevented;
      },
      __listeners: elListeners,
      focus() { doc.activeElement = this; },
      scrollIntoView() {},
      scrollTo() {},
      getBoundingClientRect() {
        return { left: 100, right: 260, top: 100, bottom: 136, width: 160, height: 36 };
      },
      click() {
        if (this.disabled) return;
        this.dispatchEvent({ type: 'click', bubbles: true });
      },
      querySelectorAll(sel: string): any[] {
        const parts = sel.trim().split(/\s+/);
        const search = (root: any, partIdx: number): any[] => {
          const token = parts[partIdx];
          const found: any[] = [];
          for (const c of root.children ?? []) {
            if (matchesSingle(c, token)) {
              if (partIdx === parts.length - 1) found.push(c);
              else found.push(...search(c, partIdx + 1));
            }
            found.push(...search(c, partIdx));
          }
          return [...new Set(found)];
        };
        return search(this, 0);
      },
      querySelector(sel: string): any {
        return this.querySelectorAll(sel)[0] ?? null;
      },
    };
    return el;
  };
  const doc: any = {
    nodeType: 9,
    activeElement: null,
    defaultView: null as any,
    body: null as any,
    documentElement: null as any,
    createElement(tag: string) {
      const n = createNode(tag);
      n.ownerDocument = doc;
      return n;
    },
    createElementNS(_ns: string, tag: string) {
      return doc.createElement(tag);
    },
    createTextNode(text: string) {
      return { nodeType: 3, nodeValue: text, textContent: text, ownerDocument: doc, parentNode: null };
    },
    createComment() {
      return { nodeType: 8, ownerDocument: doc, parentNode: null };
    },
    addEventListener(type: string, fn: EventListener) {
      if (!docListeners.has(type)) docListeners.set(type, new Set());
      docListeners.get(type)!.add(fn);
    },
    removeEventListener(type: string, fn: EventListener) {
      docListeners.get(type)?.delete(fn);
    },
    getElementById(id: string) { return body.querySelector(`#${id}`); },
    querySelector(sel: string) { return body.querySelector(sel); },
    querySelectorAll(sel: string) { return body.querySelectorAll(sel); },
  };
  const body = doc.createElement('body');
  doc.body = body;
  doc.documentElement = doc.createElement('html');
  doc.documentElement.appendChild(body);
  const win: any = {
    document: doc,
    innerWidth: 1280,
    innerHeight: 800,
    HTMLIFrameElement: function HTMLIFrameElement() {},
    addEventListener(type: string, fn: EventListener, capture = false) {
      if (!winListeners.has(type)) winListeners.set(type, new Map([[false, new Set()], [true, new Set()]]));
      winListeners.get(type)!.get(Boolean(capture))!.add(fn);
    },
    removeEventListener(type: string, fn: EventListener, capture = false) {
      winListeners.get(type)?.get(Boolean(capture))?.delete(fn);
    },
    dispatchEvent(ev: any) {
      ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true; });
      ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true; });
      const map = winListeners.get(ev.type);
      map?.get(true)?.forEach((fn) => fn(ev));
      if (!ev.cancelBubble) map?.get(false)?.forEach((fn) => fn(ev));
    },
    matchMedia: () => ({ matches: false, addEventListener() {}, removeEventListener() {} }),
    getComputedStyle: () => ({}),
  };
  doc.defaultView = win;
  (globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
  (globalThis as any).window = win;
  (globalThis as any).document = doc;
  (globalThis as any).HTMLElement = function HTMLElement() {};
  (globalThis as any).HTMLIFrameElement = win.HTMLIFrameElement;
  (globalThis as any).CSS = { escape: (s: string) => s };
  (globalThis as any).requestAnimationFrame = (cb: () => void) => { cb(); return 0; };
  const NodeCtor: any = function Node() {};
  NodeCtor.ELEMENT_NODE = 1;
  NodeCtor.TEXT_NODE = 3;
  (globalThis as any).Node = NodeCtor;
  return { doc, win, body };
}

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
    apiMocks.listCards.mockResolvedValue([seedCardSummary]);
    apiMocks.readCard.mockResolvedValue(seedCard);
    apiMocks.deleteCard.mockResolvedValue(undefined);
    apiMocks.cardCover.mockResolvedValue(null);
    apiMocks.listChats.mockResolvedValue([seedChat]);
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
    assertConfirmCancelDefault(doc, '创建分支');
    const backdrop = doc.querySelector('.confirm-backdrop');
    act(() => { backdrop.dispatchEvent({ type: 'mousedown', target: backdrop }); });
    await flush();
    expect(apiMocks.forkChat).not.toHaveBeenCalled();

    act(() => { container.querySelector('#message-102 button[aria-label="更多操作"]').click(); });
    act(() => { container.querySelectorAll('.actions-menu-item').find((b: any) => b.textContent.includes('创建分支')).click(); });
    const confirmFork = assertConfirmCancelDefault(doc, '创建分支').confirmBtn;
    act(() => { confirmFork.click(); });
    await flush();
    expect(apiMocks.forkChat).toHaveBeenCalledWith('chat-1', 1);

    // Path 1: App.deleteCard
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
            onOpenWorldbooks={() => undefined}
            onCurrentChatDeleted={onCurrentChatDeleted}
          />
        </ConfirmProvider>,
      );
    });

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
    assertConfirmCancelDefault(doc, '删除世界书');
    const backdrop = doc.querySelector('.confirm-backdrop');
    act(() => { backdrop.dispatchEvent({ type: 'mousedown', target: backdrop }); });
    await flush();
    expect(apiMocks.deleteWorldbook).not.toHaveBeenCalled();

    act(() => { container.querySelector('[title="删除世界书"]').click(); });
    const { confirmBtn } = assertConfirmCancelDefault(doc, '删除世界书');
    act(() => { confirmBtn.click(); });
    await flush();
    expect(apiMocks.deleteWorldbook).toHaveBeenCalledWith('lore');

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
});
