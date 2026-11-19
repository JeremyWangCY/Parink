import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Switch } from './Switch';

function installMiniDom() {
  const listeners = new Map<string, Set<EventListener>>();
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
      click() {
        if (this.disabled) return;
        this.dispatchEvent({ type: 'click', bubbles: true });
      },
      querySelector(sel: string): any {
        const match = (node: any): boolean => {
          if (sel.startsWith('[role="')) {
            const role = sel.slice(7, -2);
            return node.getAttribute?.('role') === role;
          }
          return node.tagName === sel.toUpperCase();
        };
        for (const c of children) {
          if (match(c)) return c;
          const nested = c.querySelector?.(sel);
          if (nested) return nested;
        }
        return null;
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
    createTextNode(text: string) {
      return { nodeType: 3, nodeValue: text, textContent: text, ownerDocument: doc, parentNode: null };
    },
    createComment() {
      return { nodeType: 8, ownerDocument: doc, parentNode: null };
    },
    addEventListener(type: string, fn: EventListener) {
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type)!.add(fn);
    },
    removeEventListener(type: string, fn: EventListener) {
      listeners.get(type)?.delete(fn);
    },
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
    addEventListener(type: string, fn: EventListener) { doc.addEventListener(type, fn); },
    removeEventListener(type: string, fn: EventListener) { doc.removeEventListener(type, fn); },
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

describe('Switch 统一开关控件', () => {
  afterEach(() => {
    delete (globalThis as any).window;
    delete (globalThis as any).document;
  });

  it('渲染为 role="switch" 按钮，不再包含原生 checkbox', () => {
    const onHtml = renderToStaticMarkup(<Switch checked={true} label="流式输出" onChange={() => undefined} />);
    expect(onHtml).toContain('role="switch"');
    expect(onHtml).toContain('aria-checked="true"');
    expect(onHtml).toContain('aria-label="流式输出"');
    expect(onHtml).not.toContain('type="checkbox"');

    const offHtml = renderToStaticMarkup(<Switch checked={false} label="流式输出" onChange={() => undefined} />);
    expect(offHtml).toContain('aria-checked="false"');
  });

  it('点击可切换布尔状态，禁用时不会触发 onChange', () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onChange = vi.fn();

    act(() => {
      root.render(<Switch checked={false} label="启用审稿" onChange={onChange} />);
    });
    const btn = container.querySelector('[role="switch"]');
    expect(btn.getAttribute('aria-checked')).toBe('false');

    act(() => {
      btn.click();
    });
    expect(onChange).toHaveBeenCalledWith(true);

    act(() => {
      root.render(<Switch checked={true} label="启用审稿" disabled onChange={onChange} />);
    });
    expect(btn.getAttribute('aria-checked')).toBe('true');
    act(() => {
      btn.click();
    });
    expect(onChange).toHaveBeenCalledTimes(1);

    act(() => {
      root.unmount();
    });
  });
});
