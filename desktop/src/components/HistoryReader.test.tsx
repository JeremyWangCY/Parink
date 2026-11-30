import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const apiMocks = vi.hoisted(() => ({
  listMessages: vi.fn(),
  listMessagesFrom: vi.fn(),
  renderFloors: vi.fn(),
}));

vi.mock('../lib/api', () => ({ api: apiMocks }));
vi.mock('./MessageContent', () => ({
  MessageContent: ({ content }: { content: string }) => <div className="mock-content">{content}</div>,
}));

import { HistoryReader } from './HistoryReader';
import { __resetBackStackForTest } from '../lib/backStack';
import type { CharacterCard, Message } from '../types';

function installMiniDom() {
  const captureListeners = new Map<string, Set<(ev: any) => void>>();
  const bubbleListeners = new Map<string, Set<(ev: any) => void>>();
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
      style: {},
      scrollTop: 0,
      ownerDocument: null as any,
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
      get disabled() { return this.hasAttribute('disabled') || Boolean(this._disabled); },
      set disabled(v: boolean) {
        this._disabled = Boolean(v);
        if (v) attrs.set('disabled', '');
        else attrs.delete('disabled');
      },
      focus() {},
      getBoundingClientRect() { return { top: 0, left: 0, width: 100, height: 20 }; },
      appendChild(child: any) { child.parentNode = this; children.push(child); return child; },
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
      addEventListener(type: string, fn: any) {
        if (!elListeners.has(type)) elListeners.set(type, new Set());
        elListeners.get(type)!.add(fn);
      },
      removeEventListener(type: string, fn: any) { elListeners.get(type)?.delete(fn); },
      dispatchEvent(ev: any) {
        ev.target = ev.target ?? this;
        ev.currentTarget = this;
        ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true; });
        ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true; });
        ev.stopImmediatePropagation = ev.stopImmediatePropagation ?? (() => { ev.cancelBubble = true; ev._immediateStopped = true; });
        let cur: any = this;
        while (cur && !ev.cancelBubble) {
          ev.currentTarget = cur;
          cur.__listeners?.get(ev.type)?.forEach((fn: any) => fn(ev));
          cur = cur.parentNode;
        }
        return !ev.defaultPrevented;
      },
      click() {
        if (this.disabled) return;
        this.dispatchEvent({ type: 'click', bubbles: true });
      },
      __listeners: elListeners,
      get textContent(): string { return children.map((c) => c.textContent ?? '').join(''); },
      set textContent(v: string) { children.length = 0; if (v) children.push(createText(String(v))); },
      querySelector(sel: string) { return this.querySelectorAll(sel)[0] ?? null; },
      querySelectorAll(sel: string) {
        const out: any[] = [];
        const walk = (n: any) => {
          if (n.nodeType === 1 && matches(n, sel)) out.push(n);
          for (const c of n.children ?? []) walk(c);
        };
        for (const c of children) walk(c);
        return out;
      },
    };
    return el;
  };
  const createText = (data: string): any => ({
    nodeType: 3, nodeName: '#text', nodeValue: data, parentNode: null, ownerDocument: null,
    get textContent() { return this.nodeValue; },
    set textContent(v: string) { this.nodeValue = String(v); },
  });
  const matches = (el: any, sel: string): boolean => {
    if (sel.startsWith('[')) {
      const m = sel.match(/^\[([^=\]]+)(?:="([^"]*)")?\]$/);
      if (!m) return false;
      return m[2] === undefined ? el.hasAttribute(m[1]) : el.getAttribute(m[1]) === m[2];
    }
    return el.tagName === sel.toUpperCase();
  };
  const doc: any = {
    nodeType: 9,
    activeElement: null,
    defaultView: null as any,
    body: createNode('body'),
    documentElement: createNode('html'),
    createElement(tag: string) { const n = createNode(tag); n.ownerDocument = doc; return n; },
    createElementNS(_ns: string, tag: string) { const n = createNode(tag); n.ownerDocument = doc; return n; },
    createTextNode(text: string) { const n = createText(text); n.ownerDocument = doc; return n; },
    createComment() { return { nodeType: 8, ownerDocument: doc, parentNode: null }; },
    addEventListener() {},
    removeEventListener() {},
  };
  doc.body.ownerDocument = doc;
  const win: any = {
    document: doc,
    HTMLIFrameElement: function HTMLIFrameElement() {},
    history: { pushState: vi.fn(), back: vi.fn() },
    addEventListener(type: string, fn: any, capture?: boolean) {
      const bucket = capture ? captureListeners : bubbleListeners;
      if (!bucket.has(type)) bucket.set(type, new Set());
      bucket.get(type)!.add(fn);
    },
    removeEventListener(type: string, fn: any, capture?: boolean) {
      const bucket = capture ? captureListeners : bubbleListeners;
      bucket.get(type)?.delete(fn);
    },
    dispatchEvent(ev: any) {
      ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true; });
      ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true; });
      ev.stopImmediatePropagation = ev.stopImmediatePropagation ?? (() => { ev.cancelBubble = true; ev._immediateStopped = true; });
      for (const fn of [...(captureListeners.get(ev.type) ?? [])]) {
        if (ev._immediateStopped) break;
        fn(ev);
      }
      if (!ev.cancelBubble && !ev._immediateStopped) {
        for (const fn of [...(bubbleListeners.get(ev.type) ?? [])]) {
          if (ev._immediateStopped) break;
          fn(ev);
        }
      }
      return !ev.defaultPrevented;
    },
  };
  doc.defaultView = win;
  vi.stubGlobal('window', win);
  vi.stubGlobal('document', doc);
  vi.stubGlobal('HTMLElement', function HTMLElement() {});
  vi.stubGlobal('HTMLIFrameElement', win.HTMLIFrameElement);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  return { doc, win };
}

const flush = async () => {
  for (let i = 0; i < 6; i++) {
    await act(async () => { await Promise.resolve(); });
  }
};

const card: CharacterCard = {
  raw: {},
  spec: 'chara_card_v2',
  name: '林雾',
  description: '',
  personality: '',
  scenario: '',
  firstMes: '',
  mesExample: '',
  alternateGreetings: [],
  tags: [],
  creator: '',
  characterVersion: '1.0',
  creatorNotes: '',
  systemPrompt: '',
  postHistoryInstructions: '',
  extensions: {},
  book: null,
};

const makeMsg = (seq: number): Message => ({
  id: 100 + seq,
  chatId: 'chat-1',
  seq,
  role: seq % 2 === 0 ? 'assistant' : 'user',
  content: `楼层 ${seq}`,
  createdAt: 1700000000000 + seq * 1000,
  variables: null,
  swipes: null,
  swipeId: 0,
});

describe('HistoryReader', () => {
  beforeEach(() => {
    __resetBackStackForTest();
    apiMocks.listMessages.mockReset();
    apiMocks.listMessagesFrom.mockReset();
    apiMocks.renderFloors.mockReset();
    apiMocks.renderFloors.mockResolvedValue({});
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('does not dead-end when clicking prev hits an empty seq gap (missing seq 0)', async () => {
    const { doc } = installMiniDom();
    const container = doc.createElement('div');
    doc.body.appendChild(container);
    const root = createRoot(container);

    // Target is seq 11; 10 messages before (seqs 1..10, seq 0 deleted) so hasPrev starts true.
    const beforeTen = Array.from({ length: 10 }, (_, i) => makeMsg(i + 1));
    const fromTarget = [makeMsg(11), makeMsg(12)];
    apiMocks.listMessages
      .mockResolvedValueOnce(beforeTen) // initial target load (before 11, limit 10)
      .mockResolvedValueOnce([]); // clicking prev (before 1, limit 30) returns empty
    apiMocks.listMessagesFrom.mockResolvedValueOnce(fromTarget);

    act(() => {
      root.render(
        <HistoryReader
          target={makeMsg(11)}
          card={card}
          latestSeq={50}
          illustrationsByMsg={new Map()}
          onClose={() => undefined}
        />,
      );
    });
    await flush();

    const prevBtn = container.querySelector('[aria-label="上一页楼层"]');
    const nextBtn = container.querySelector('[aria-label="下一页楼层"]');
    expect(prevBtn.disabled).toBe(false);
    expect(nextBtn.disabled).toBe(false);
    expect(container.textContent).toContain('历史楼层 #1–#12');

    // Click Prev -> backend returns [] -> should disable Prev, keep current page & Next enabled (no error state)
    act(() => { prevBtn.click(); });
    await flush();

    expect(apiMocks.listMessages).toHaveBeenCalledTimes(2);
    expect(container.textContent).toContain('历史楼层 #1–#12');
    expect(container.textContent).not.toContain('无法读取这一页楼层');
    expect(prevBtn.disabled).toBe(true);
    expect(nextBtn.disabled).toBe(false);

    act(() => { root.unmount(); });
  });

  it('closes on window Escape regardless of focus and blocks propagation to App bubble listener', async () => {
    const { doc, win } = installMiniDom();
    const container = doc.createElement('div');
    doc.body.appendChild(container);
    const root = createRoot(container);

    apiMocks.listMessages.mockResolvedValueOnce([]);
    apiMocks.listMessagesFrom.mockResolvedValueOnce([makeMsg(0)]);

    const onClose = vi.fn();
    const appBubbleHandler = vi.fn();
    win.addEventListener('keydown', appBubbleHandler);

    act(() => {
      root.render(
        <HistoryReader
          target={makeMsg(0)}
          card={card}
          latestSeq={5}
          illustrationsByMsg={new Map()}
          onClose={onClose}
        />,
      );
    });
    await flush();

    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(appBubbleHandler).not.toHaveBeenCalled();

    win.removeEventListener('keydown', appBubbleHandler);
    act(() => { root.unmount(); });
  });
});
