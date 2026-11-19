import { act, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  edgeSelectableIndex,
  initialActiveIndex,
  nextSelectableIndex,
  Select,
  type SelectOption,
} from './Select';

function installMiniDom() {
  const docListeners = new Map<string, Set<EventListener>>();
  const winListeners = new Map<string, Set<EventListener>>();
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
      get id() { return attrs.get('id') ?? ''; },
      set id(v: string) { attrs.set('id', String(v)); },
      get className() { return attrs.get('class') ?? ''; },
      set className(v: string) { attrs.set('class', String(v)); },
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
      getBoundingClientRect() {
        return { left: 100, right: 260, top: 100, bottom: 136, width: 160, height: 36 };
      },
      click() {
        if (this.disabled) return;
        this.dispatchEvent({ type: 'click', bubbles: true });
      },
      querySelectorAll(sel: string): any[] {
        const out: any[] = [];
        const match = (node: any): boolean => {
          if (sel.startsWith('#')) return node.getAttribute?.('id') === sel.slice(1);
          if (sel.startsWith('[role="')) return node.getAttribute?.('role') === sel.slice(7, -2);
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
    addEventListener(type: string, fn: EventListener) {
      if (!docListeners.has(type)) docListeners.set(type, new Set());
      docListeners.get(type)!.add(fn);
    },
    removeEventListener(type: string, fn: EventListener) {
      docListeners.get(type)?.delete(fn);
    },
    dispatchEvent(ev: any) {
      docListeners.get(ev.type)?.forEach((fn) => fn(ev));
    },
    querySelector(sel: string) {
      return body.querySelector(sel);
    },
    querySelectorAll(sel: string) {
      return body.querySelectorAll(sel);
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
    addEventListener(type: string, fn: EventListener) {
      if (!winListeners.has(type)) winListeners.set(type, new Set());
      winListeners.get(type)!.add(fn);
    },
    removeEventListener(type: string, fn: EventListener) {
      winListeners.get(type)?.delete(fn);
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
  (globalThis as any).CSS = { escape: (s: string) => s };
  return { doc, win, body };
}

const sampleOptions: SelectOption[] = [
  { value: 'openai', label: 'OpenAI 兼容' },
  { value: 'claude', label: 'Claude', disabled: true },
  { value: 'gemini', label: 'Gemini' },
];

describe('Select 统一应用内下拉选择器', () => {
  afterEach(() => {
    delete (globalThis as any).window;
    delete (globalThis as any).document;
    delete (globalThis as any).CSS;
  });

  it('渲染为带 ARIA 的组合框按钮，不使用原生 <select>', () => {
    const html = renderToStaticMarkup(
      <Select value="openai" options={sampleOptions} ariaLabel="协议" onChange={() => undefined} />,
    );
    expect(html).toContain('role="combobox"');
    expect(html).toContain('aria-haspopup="listbox"');
    expect(html).toContain('aria-expanded="false"');
    expect(html).toContain('aria-label="协议"');
    expect(html).toContain('OpenAI 兼容');
    expect(html).not.toContain('<select');
  });

  it('纯导航辅助函数跳过禁用项并支持循环与首尾跳转', () => {
    expect(initialActiveIndex(sampleOptions, 'claude')).toBe(0);
    expect(initialActiveIndex(sampleOptions, 'gemini')).toBe(2);
    expect(nextSelectableIndex(sampleOptions, 0, 1)).toBe(2);
    expect(nextSelectableIndex(sampleOptions, 2, 1)).toBe(0);
    expect(nextSelectableIndex(sampleOptions, 0, -1)).toBe(2);
    expect(edgeSelectableIndex(sampleOptions, 'start')).toBe(0);
    expect(edgeSelectableIndex(sampleOptions, 'end')).toBe(2);
  });

  it('点击展开浮层、选择值并关闭，点外部取消关闭', () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    const outside = doc.createElement('div');
    body.appendChild(container);
    body.appendChild(outside);
    const root = createRoot(container);
    const onChange = vi.fn();

    function Harness() {
      const [val, setVal] = useState('openai');
      return (
        <Select
          value={val}
          options={sampleOptions}
          ariaLabel="协议"
          onChange={(next) => {
            setVal(next);
            onChange(next);
          }}
        />
      );
    }

    act(() => { root.render(<Harness />); });
    const trigger = container.querySelector('[role="combobox"]');
    expect(trigger.getAttribute('aria-expanded')).toBe('false');

    // 点击打开
    act(() => { trigger.click(); });
    expect(trigger.getAttribute('aria-expanded')).toBe('true');
    const listbox = doc.querySelector('[role="listbox"]');
    expect(listbox).not.toBeNull();
    const opts = doc.querySelectorAll('[role="option"]');
    expect(opts.length).toBe(3);

    // 点外部关闭，不触发 onChange
    act(() => {
      doc.dispatchEvent({ type: 'mousedown', target: outside });
    });
    expect(trigger.getAttribute('aria-expanded')).toBe('false');
    expect(doc.querySelector('[role="listbox"]')).toBeNull();
    expect(onChange).not.toHaveBeenCalled();

    // 再次打开并点击第 3 项 (Gemini)
    act(() => { trigger.click(); });
    const geminiOpt = doc.querySelectorAll('[role="option"]')[2];
    act(() => { geminiOpt.click(); });
    expect(onChange).toHaveBeenCalledWith('gemini');
    expect(trigger.getAttribute('aria-expanded')).toBe('false');
    expect(trigger.textContent).toContain('Gemini');
    expect(doc.activeElement === trigger).toBe(true);

    act(() => { root.unmount(); });
  });

  it('支持键盘 ArrowDown / ArrowUp / Home / End / Enter / Escape 导航', () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onChange = vi.fn();

    function Harness() {
      const [val, setVal] = useState('openai');
      return (
        <Select
          value={val}
          options={sampleOptions}
          ariaLabel="协议"
          onChange={(next) => {
            setVal(next);
            onChange(next);
          }}
        />
      );
    }

    act(() => { root.render(<Harness />); });
    const trigger = container.querySelector('[role="combobox"]');

    // ArrowDown 打开并聚焦 listbox
    act(() => {
      trigger.dispatchEvent({ type: 'keydown', key: 'ArrowDown', bubbles: true });
    });
    expect(trigger.getAttribute('aria-expanded')).toBe('true');
    let listbox = doc.querySelector('[role="listbox"]');
    expect(doc.activeElement).toBe(listbox);

    // ArrowDown 跳过禁用的 claude 到 index 2 (gemini)，再按 Escape 取消不改值
    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: 'ArrowDown', bubbles: true });
    });
    expect(listbox.getAttribute('aria-activedescendant')).toContain('-2');

    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: 'Escape', bubbles: true });
    });
    expect(trigger.getAttribute('aria-expanded')).toBe('false');
    expect(onChange).not.toHaveBeenCalled();
    expect(doc.activeElement === trigger).toBe(true);

    // ArrowUp 打开，End 跳到末尾并 Enter 确认选中
    act(() => {
      trigger.dispatchEvent({ type: 'keydown', key: 'ArrowUp', bubbles: true });
    });
    listbox = doc.querySelector('[role="listbox"]');
    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: 'End', bubbles: true });
    });
    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: 'Enter', bubbles: true });
    });
    expect(onChange).toHaveBeenCalledWith('gemini');
    expect(trigger.getAttribute('aria-expanded')).toBe('false');
    expect(doc.activeElement === trigger).toBe(true);

    // 再次打开并用 Home + Space 选中第一项 (OpenAI 兼容)
    act(() => { trigger.click(); });
    listbox = doc.querySelector('[role="listbox"]');
    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: 'Home', bubbles: true });
    });
    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: ' ', bubbles: true });
    });
    expect(onChange).toHaveBeenCalledWith('openai');
    expect(trigger.getAttribute('aria-expanded')).toBe('false');

    // 再次打开并按 Tab 关闭
    act(() => { trigger.click(); });
    listbox = doc.querySelector('[role="listbox"]');
    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: 'Tab', bubbles: true });
    });
    expect(trigger.getAttribute('aria-expanded')).toBe('false');

    act(() => { root.unmount(); });
  });
});
