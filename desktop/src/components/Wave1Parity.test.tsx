import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { describe, expect, it, vi } from 'vitest';

const apiMocks = vi.hoisted(() => ({
  renderFloors: vi.fn(async () => ({})),
  webSearchConfig: vi.fn(async () => ({ enabled: false })),
  deleteChat: vi.fn(async () => undefined),
  renameChat: vi.fn(async () => undefined),
}));

vi.mock('../lib/api', () => ({
  api: apiMocks,
}));

import { ConfirmProvider } from './ConfirmDialog';
import { Sidebar } from './Sidebar';
import { ChatView } from './ChatView';
import type { CardSummary, CharacterCard, ChatSummary, Message, ModelProfile } from '../types';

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
  return { doc, body };
}

const flush = async () => {
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();
  });
};

const cardSummary: CardSummary = {
  id: 'card-1', name: '艾拉', creator: '作者', tags: [], hasCover: false,
  sourceSha256: 'a', cardSha256: 'b', importedAt: 1, updatedAt: 1,
};
const card: CharacterCard = {
  name: '艾拉', spec: 'chara_card_v2', description: 'desc', personality: '',
  scenario: '', firstMes: '欢迎', mesExample: '', systemPrompt: '', postHistoryInstructions: '',
  creatorNotes: '', creator: '作者', characterVersion: '1', tags: [], alternateGreetings: [],
  book: null, extensions: {}, raw: {},
};
const chat: ChatSummary = {
  id: 'chat-1', cardId: 'card-1', title: '酒馆', openingId: 'primary',
  createdAt: 1, updatedAt: 1, preview: '', floors: 4,
};
const profile: ModelProfile = {
  id: 'prof-1', name: '主力', kind: 'responses', endpoint: 'https://api.openai.com/v1',
  model: 'gpt-5', temperature: 0.8, maxTokens: 2048, updatedAt: 1,
  serviceId: 'svc-1', serviceName: 'OpenAI', reasoning: 'medium', contextSize: 32000,
};

describe('Wave 1 parity UI surfaces', () => {
  it('Sidebar exposes JSONL import button only when a card is selected and triggers handler', async () => {
    const { body } = installMiniDom();
    const container = body.ownerDocument.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onImportChat = vi.fn(async () => undefined);

    act(() => {
      root.render(
        <ConfirmProvider>
          <Sidebar
            cards={[cardSummary]}
            covers={{}}
            chats={[chat]}
            selectedCardId="card-1"
            currentChatId="chat-1"
            onSelectCard={() => undefined}
            onSelectChat={() => undefined}
            onImport={async () => undefined}
            onImportChat={onImportChat}
            onNewChat={() => undefined}
            onDeleteCard={() => undefined}
            onEditCard={() => undefined}
            onOpenSettings={() => undefined}
            onOpenWorldbooks={() => undefined}
            onCurrentChatDeleted={() => undefined}
          />
        </ConfirmProvider>,
      );
    });

    const btn = container
      .querySelectorAll('button')
      .find((b: any) => b.getAttribute('aria-label') === '导入 JSONL 对话');
    expect(btn).toBeTruthy();
    act(() => { btn.click(); });
    await flush();
    expect(onImportChat).toHaveBeenCalledTimes(1);

    act(() => { root.unmount(); });
  });

  it('ChatView renders 保存并重算状态 only for last assistant floor and dispatches correct callback', async () => {
    const { body } = installMiniDom();
    const container = body.ownerDocument.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onEditMessage = vi.fn(async () => undefined);
    const onEditMessageAndRecompute = vi.fn(async () => undefined);
    const messages: Message[] = [
      { id: 101, chatId: 'chat-1', seq: 0, role: 'opening', content: '开场。', createdAt: 1, variables: null, swipes: null, swipeId: 0 },
      { id: 102, chatId: 'chat-1', seq: 1, role: 'assistant', content: '上一轮回复。', createdAt: 2, variables: null, swipes: null, swipeId: 0 },
      { id: 103, chatId: 'chat-1', seq: 2, role: 'user', content: '玩家发言。', createdAt: 3, variables: null, swipes: null, swipeId: 0 },
      { id: 104, chatId: 'chat-1', seq: 3, role: 'assistant', content: '最后一楼。', createdAt: 4, variables: null, swipes: null, swipeId: 0 },
    ];

    act(() => {
      root.render(
        <ConfirmProvider>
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
            onOpenSettings={() => undefined}
            settingsOpen={false}
            onSearch={async () => []}
            onOpenWorkbench={() => undefined}
            onOpenStory={() => undefined}
            onOpenDice={() => undefined}
            onReview={() => undefined}
            onEditMessage={onEditMessage}
            onEditMessageAndRecompute={onEditMessageAndRecompute}
            onDeleteAfter={async () => undefined}
            onForkFrom={async () => undefined}
            onLoadOlderUpTo={async () => undefined}
            memoryOptions={[]}
            illustrations={[]}
            onIllustrate={async () => undefined}
            onDeleteIllustration={async () => undefined}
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

    const openEditorFor = (msgId: number) => {
      const article = container.querySelector(`#message-${msgId}`);
      act(() => { article.querySelector('[aria-label="更多操作"]').click(); });
      const editBtn = article.querySelectorAll('.actions-menu-item').find((item: any) => item.textContent.includes('编辑'));
      act(() => { editBtn.click(); });
    };

    // 非最后一楼 AI 消息：不出现「保存并重算状态」
    openEditorFor(102);
    let buttons = container.querySelectorAll('.message-editor-actions button').map((b: any) => b.textContent);
    expect(buttons).toContain('保存');
    expect(buttons).not.toContain('保存并重算状态');

    // 最后一楼（AI）：同时出现「保存」与「保存并重算状态」
    openEditorFor(104);
    const actionBtns = container.querySelectorAll('.message-editor-actions button');
    buttons = actionBtns.map((b: any) => b.textContent);
    expect(buttons).toContain('保存');
    expect(buttons).toContain('保存并重算状态');

    const recomputeBtn = actionBtns.find((b: any) => b.textContent === '保存并重算状态');
    act(() => { recomputeBtn.click(); });
    await flush();
    expect(onEditMessageAndRecompute).toHaveBeenCalledWith(104, '最后一楼。');
    expect(onEditMessage).not.toHaveBeenCalled();

    // 重新打开后点击普通「保存」走 onEditMessage
    openEditorFor(104);
    const saveBtn = container.querySelectorAll('.message-editor-actions button').find((b: any) => b.textContent.includes('保存') && !b.textContent.includes('重算'));
    act(() => { saveBtn.click(); });
    await flush();
    expect(onEditMessage).toHaveBeenCalledWith(104, '最后一楼。');

    act(() => { root.unmount(); });
  });
});
