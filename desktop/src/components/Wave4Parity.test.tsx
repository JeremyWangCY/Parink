import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const apiMocks = vi.hoisted(() => ({
  textDiff: vi.fn(async () => []),
  storyGet: vi.fn(async () => ({ threads: [], clues: [], options: [], script: null })),
  listPlotThreads: vi.fn(async () => []),
  chatScriptState: vi.fn(),
  seekChatScript: vi.fn(),
  readCard: vi.fn(),
  cardSettingsGet: vi.fn(),
  cardSettingsSave: vi.fn(),
  workbenchProfile: vi.fn(async () => null),
  listSheets: vi.fn(async () => []),
  sheetDetail: vi.fn(async () => []),
  listProfiles: vi.fn(async () => []),
  cardCover: vi.fn(async () => null),
  getWorldbookBinding: vi.fn(async () => ({ primary: null, additional: [] })),
  setWorldbookBinding: vi.fn(async (_id: string, b: unknown) => b),
  listWorldbooks: vi.fn(async () => []),
  listWritingSkills: vi.fn(async () => ({ catalog: [], enabled: [] })),
  listImageStyles: vi.fn(async () => []),
  settingsBundle: vi.fn(async () => ({})),
  listStoryScripts: vi.fn<() => Promise<Array<{ name: string; chars: number }>>>(async () => []),
}));

vi.mock('../lib/api', () => ({
  api: apiMocks,
}));

vi.mock('@tauri-apps/plugin-dialog', () => ({
  open: vi.fn(async () => null),
  save: vi.fn(async () => null),
}));

import { buildFrameDocument, hitRectsToClipPath } from '../lib/cardFrames';
import { CardStudio } from './CardStudio';
import { ConfirmProvider } from './ConfirmDialog';
import { ReviewDialog } from './ReviewDialog';
import { StoryPanel } from './StoryPanel';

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

  class MiniNode {
    get value(): string { return (this as any).__value ?? ''; }
    set value(v: string) { (this as any).__value = String(v); }
  }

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
      __value: '',
      get type() { return attrs.get('type') ?? (tagName.toLowerCase() === 'textarea' ? 'textarea' : 'text'); },
      set type(v: string) { attrs.set('type', String(v)); },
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
      attachEvent() {},
      detachEvent() {},
    };
    Object.setPrototypeOf(el, MiniNode.prototype);
    return el;
  };
  const doc: any = {
    nodeType: 9,
    activeElement: null,
    defaultView: null as any,
    body: null as any,
    documentElement: null as any,
    oninput: null,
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
  (globalThis as any).HTMLInputElement = function HTMLInputElement() {};
  (globalThis as any).HTMLTextAreaElement = function HTMLTextAreaElement() {};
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
  for (let i = 0; i < 6; i++) {
    await act(async () => { await Promise.resolve(); });
  }
};

describe('Wave 4 parity helpers & components', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('builds safe CardFrame documents and CSS hit clip-paths', () => {
    const doc = buildFrameDocument({
      html: '<html><head><title>UI</title></head><body><script>const s = "</script>";</script></body></html>',
      data: { charName: '艾琳', bad: '</script>' },
      scripts: ['window.__helperLoaded = true;'],
      frameId: 'f-1',
    });
    expect(doc).toContain('window.__gorp=');
    expect(doc).toContain('<\\/script>');
    expect(doc).toContain('window.GoRPHost=');
    expect(doc.indexOf('window.GoRPHost=')).toBeLessThan(doc.indexOf('window.__helperLoaded'));

    const layerDoc = buildFrameDocument({
      html: '',
      data: { chatId: 'c1' },
      scripts: ['/*r*/'],
      frameId: 'f-2',
      helpers: [{ name: 'HUD', code: 'const schema = z.object({});', buttons: ['打开面板'] }],
      layer: '/*layer*/',
    });
    expect(layerDoc).toContain('__gorpZod()');
    expect(layerDoc).toContain('__gorpScriptBegin("HUD",["打开面板"])');

    expect(hitRectsToClipPath([])).toBeUndefined();
    expect(hitRectsToClipPath([{ x: 10, y: 20, w: 100, h: 40 }])).toBe('path("M10 20H110V60H10Z")');
  });

  it('shows ReviewDialog rewrite button only on last floor with issues and triggers callbacks', async () => {
    const { body } = installMiniDom();
    const rootEl = body.ownerDocument.createElement('div');
    body.appendChild(rootEl);
    const root = createRoot(rootEl);

    const onApply = vi.fn(async () => {});
    const onRestore = vi.fn(async () => {});
    const onRewrite = vi.fn(async () => {});
    const onRerun = vi.fn(async () => {});
    const record = {
      messageId: 7,
      chatId: 'c1',
      original: '初稿',
      revised: '终稿',
      score: 5,
      issues: ['角色OOC', '节奏过快'],
      fixes: [],
      applied: 0,
      at: 1,
      model: 'gpt-4o',
    };

    act(() => {
      root.render(
        <ReviewDialog
          open
          record={record}
          isLastFloor={false}
          onClose={() => {}}
          onApply={onApply}
          onRestore={onRestore}
          onRewrite={onRewrite}
          onRerun={onRerun}
        />,
      );
    });
    await flush();
    expect(rootEl.textContent).not.toContain('按问题重写');
    expect(rootEl.textContent).toContain('重新评审');

    act(() => {
      root.render(
        <ReviewDialog
          open
          record={record}
          isLastFloor
          onClose={() => {}}
          onApply={onApply}
          onRestore={onRestore}
          onRewrite={onRewrite}
          onRerun={onRerun}
        />,
      );
    });
    await flush();

    const rewriteBtn = rootEl.querySelectorAll('button').find((b: any) => b.textContent === '按问题重写');
    expect(rewriteBtn).toBeTruthy();
    await act(async () => { rewriteBtn.click(); await Promise.resolve(); });
    expect(onRewrite).toHaveBeenCalledWith('角色OOC；节奏过快');

    act(() => root.unmount());
  });

  it('renders bound library ScriptSheet chunks in StoryPanel and seeks on click', async () => {
    const { body } = installMiniDom();
    const rootEl = body.ownerDocument.createElement('div');
    body.appendChild(rootEl);
    const root = createRoot(rootEl);

    apiMocks.chatScriptState.mockResolvedValue({
      name: '雨夜车站',
      text: '第一块剧情。\n第二块剧情。',
      offset: 0,
      step: 500,
      percent: 0,
      currentChunk: 0,
      chunks: [
        { index: 0, start: 0, end: 6, preview: '第一块剧情。', text: '第一块剧情。' },
        { index: 1, start: 7, end: 13, preview: '第二块剧情。', text: '第二块剧情。' },
      ],
    });
    apiMocks.seekChatScript.mockResolvedValue({
      name: '雨夜车站',
      text: '第一块剧情。\n第二块剧情。',
      offset: 7,
      step: 500,
      percent: 53,
      currentChunk: 1,
      chunks: [
        { index: 0, start: 0, end: 6, preview: '第一块剧情。', text: '第一块剧情。' },
        { index: 1, start: 7, end: 13, preview: '第二块剧情。', text: '第二块剧情。' },
      ],
    });

    const notify = vi.fn();
    act(() => {
      root.render(<StoryPanel open chatId="c1" onClose={() => {}} notify={notify} />);
    });
    await flush();

    expect(rootEl.textContent).toContain('绑定剧本 · 雨夜车站');
    expect(rootEl.textContent).toContain('#2');
    const chunks = rootEl.querySelectorAll('.script-chunk');
    expect(chunks.length).toBe(2);
    act(() => { chunks[1].click(); });
    await flush();

    const seekBtn = rootEl.querySelectorAll('button').find((b: any) => b.textContent === '从这里继续');
    expect(seekBtn).toBeTruthy();
    await act(async () => { seekBtn.click(); await Promise.resolve(); });
    expect(apiMocks.seekChatScript).toHaveBeenCalledWith('c1', 7);

    act(() => root.unmount());
  });

  it('binds StoryScripts and scriptStep in CardStudio without native select or checkbox inputs', async () => {
    const { body } = installMiniDom();
    const rootEl = body.ownerDocument.createElement('div');
    body.appendChild(rootEl);
    const root = createRoot(rootEl);

    apiMocks.readCard.mockResolvedValue({
      raw: {},
      spec: 'chara_card_v2',
      name: '艾琳',
      description: '',
      personality: '',
      scenario: '',
      firstMes: '开场',
      mesExample: '',
      systemPrompt: '',
      postHistoryInstructions: '',
      creatorNotes: '',
      creator: '',
      characterVersion: '',
      tags: [],
      alternateGreetings: [],
      book: null,
      extensions: {},
    });
    apiMocks.cardSettingsGet.mockResolvedValue({
      script: '雨夜车站',
      scriptStep: 1500,
    });
    apiMocks.listStoryScripts.mockResolvedValue([{ name: '雨夜车站', chars: 4200 }]);

    act(() => {
      root.render(
        <ConfirmProvider>
          <CardStudio
            open
            cardId="card-1"
            onClose={() => {}}
            onChanged={() => {}}
            onReload={async () => {}}
            notify={() => {}}
          />
        </ConfirmProvider>,
      );
    });
    await flush();

    const settingsTab = rootEl.querySelectorAll('button').find((b: any) => b.textContent.includes('设置'));
    act(() => { settingsTab.click(); });
    await flush();

    expect(rootEl.textContent).not.toContain('剧本绑定');
    expect(rootEl.textContent).toContain('篇幅范围（字符）');
    expect(rootEl.textContent).toContain('AI 抢话');
    expect(rootEl.textContent).toContain('转述输入');
    expect(rootEl.querySelectorAll('select').length).toBe(0);
    const checkboxes = rootEl.querySelectorAll('input').filter((n: any) => n.type === 'checkbox');
    expect(checkboxes.length).toBe(0);

    act(() => root.unmount());
  });
});
