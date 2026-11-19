import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it } from 'vitest';
import { ConfirmDialog, ConfirmProvider, useConfirm } from './ConfirmDialog';

function installMiniDom() {
  const winListeners = new Map<string, Map<boolean, Set<EventListener>>>();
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
      ownerDocument: null as any,
      get className() { return attrs.get('class') ?? ''; },
      set className(v: string) { attrs.set('class', String(v)); },
      get textContent(): string {
        return children.map((c) => c.textContent ?? c.nodeValue ?? '').join('');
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
      click() { this.dispatchEvent({ type: 'click', bubbles: true }); },
      querySelectorAll(sel: string): any[] {
        const out: any[] = [];
        const match = (node: any): boolean => {
          if (sel.startsWith('.')) return (node.getAttribute?.('class') ?? '').split(/\s+/).includes(sel.slice(1));
          if (sel.startsWith('[role="')) return node.getAttribute?.('role') === sel.slice(7, -2);
          if (sel.startsWith('[data-default-action="')) return node.getAttribute?.('data-default-action') === sel.slice(22, -2);
          return node.tagName === sel.toUpperCase();
        };
        for (const c of children) {
          if (match(c)) out.push(c);
          if (c.querySelectorAll) out.push(...c.querySelectorAll(sel));
        }
        return out;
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
    addEventListener() {},
    removeEventListener() {},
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
    getComputedStyle: () => ({}),
  };
  doc.defaultView = win;
  (globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
  (globalThis as any).window = win;
  (globalThis as any).document = doc;
  (globalThis as any).HTMLElement = function HTMLElement() {};
  (globalThis as any).HTMLIFrameElement = win.HTMLIFrameElement;
  const NodeCtor: any = function Node() {};
  NodeCtor.ELEMENT_NODE = 1;
  NodeCtor.TEXT_NODE = 3;
  (globalThis as any).Node = NodeCtor;
  return { doc, win, body };
}

describe('ConfirmDialog 统一确认弹窗', () => {
  afterEach(() => {
    delete (globalThis as any).window;
    delete (globalThis as any).document;
  });

  it('渲染为 alertdialog，取消按钮排在首位且标记为默认安全动作', () => {
    const html = renderToStaticMarkup(
      <ConfirmDialog
        open={true}
        title="删除角色卡"
        message="删除「艾拉」及其全部对话？此操作不可撤销。"
        confirmLabel="确认删除"
        onConfirm={() => undefined}
        onCancel={() => undefined}
      />,
    );
    expect(html).toContain('role="alertdialog"');
    expect(html).toContain('aria-modal="true"');
    expect(html).toContain('data-default-action="cancel"');
    const cancelIdx = html.indexOf('取消');
    const confirmIdx = html.indexOf('确认删除');
    expect(cancelIdx).toBeGreaterThan(-1);
    expect(confirmIdx).toBeGreaterThan(cancelIdx);
  });

  it('打开时默认聚焦取消按钮，Escape / 点遮罩 / 取消返回 false，确认返回 true', async () => {
    const { doc, win, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const results: boolean[] = [];
    let triggerConfirm!: () => void;

    function Trigger() {
      const confirm = useConfirm();
      triggerConfirm = () => {
        void confirm({
          title: '删除世界书',
          message: '确认删除？',
          confirmLabel: '确认删除',
          tone: 'danger',
        }).then((accepted) => results.push(accepted));
      };
      return <button type="button" className="opener" onClick={triggerConfirm}>删除</button>;
    }

    act(() => {
      root.render(
        <ConfirmProvider>
          <Trigger />
        </ConfirmProvider>,
      );
    });
    const opener = container.querySelector('.opener');
    opener.focus();

    // 1. 打开后默认聚焦取消按钮
    act(() => { opener.click(); });
    const cancelBtn = doc.querySelector('.confirm-cancel');
    const confirmBtn = doc.querySelector('.confirm-danger');
    expect(cancelBtn).not.toBeNull();
    expect(confirmBtn).not.toBeNull();
    expect(doc.activeElement === cancelBtn).toBe(true);

    // Tab 切换到确认按钮，再 Tab 绕回取消按钮
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Tab', shiftKey: false }); });
    expect(doc.activeElement === confirmBtn).toBe(true);
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Tab', shiftKey: false }); });
    expect(doc.activeElement === cancelBtn).toBe(true);

    // 2. Escape 安全取消，焦点回到触发按钮
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await act(async () => { await Promise.resolve(); });
    expect(results).toEqual([false]);
    expect(doc.querySelector('[role="alertdialog"]')).toBeNull();
    expect(doc.activeElement === opener).toBe(true);

    // 3. 点击取消按钮返回 false
    act(() => { opener.click(); });
    act(() => { doc.querySelector('.confirm-cancel').click(); });
    await act(async () => { await Promise.resolve(); });
    expect(results).toEqual([false, false]);

    // 4. 点击遮罩安全取消
    act(() => { opener.click(); });
    const backdrop = doc.querySelector('.confirm-backdrop');
    act(() => {
      backdrop.dispatchEvent({ type: 'mousedown', target: backdrop });
    });
    await act(async () => { await Promise.resolve(); });
    expect(results).toEqual([false, false, false]);

    // 5. 点击确认返回 true
    act(() => { opener.click(); });
    act(() => { doc.querySelector('.confirm-danger').click(); });
    await act(async () => { await Promise.resolve(); });
    expect(results).toEqual([false, false, false, true]);

    act(() => { root.unmount(); });
  });
});
