import { act, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { MultiSelect, type MultiSelectOption } from './MultiSelect';

function installMiniDom() {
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
      click() {
        if (this.disabled) return;
        this.dispatchEvent({ type: 'click', bubbles: true });
      },
      querySelectorAll(sel: string): any[] {
        const out: any[] = [];
        const match = (node: any): boolean => {
          if (sel.startsWith('.')) return (node.getAttribute?.('class') ?? '').split(/\s+/).includes(sel.slice(1));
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
    addEventListener() {},
    removeEventListener() {},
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
    addEventListener() {},
    removeEventListener() {},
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

describe('MultiSelect 统一多选控件', () => {
  afterEach(() => {
    delete (globalThis as any).window;
    delete (globalThis as any).document;
  });

  it('渲染为 aria-multiselectable="true" 的 listbox，且不包含原生 checkbox', () => {
    const html = renderToStaticMarkup(
      <MultiSelect
        ariaLabel="导出分类"
        values={['settings', 'cards']}
        options={[
          { value: 'settings', label: '设置', description: '全局配置' },
          { value: 'texts', label: '文本', description: '对话记录' },
          { value: 'cards', label: '角色卡', disabled: true },
        ]}
        onChange={() => undefined}
      />,
    );
    expect(html).toContain('role="listbox"');
    expect(html).toContain('aria-multiselectable="true"');
    expect(html).toContain('aria-label="导出分类"');
    expect(html).toContain('role="option"');
    expect(html).toContain('aria-selected="true"');
    expect(html).toContain('aria-disabled="true"');
    expect(html).not.toContain('type="checkbox"');
  });

  it('支持点击、方向键/Home/End 导航、Enter/Space 切换，并跳过禁用项', () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onDelete = vi.fn();

    function Harness() {
      const [values, setValues] = useState<string[]>(['primary']);
      const options: MultiSelectOption[] = [
        { value: 'primary', label: '主世界书', disabled: true },
        { value: 'lore', label: '城市设定', action: <button type="button" className="del-btn" onClick={onDelete}>删除</button> },
        { value: 'magic', label: '魔法规则' },
      ];
      return <MultiSelect ariaLabel="世界书" values={values} options={options} onChange={(next) => setValues(next)} />;
    }

    act(() => { root.render(<Harness />); });
    const opts = container.querySelectorAll('[role="option"]');
    expect(opts).toHaveLength(3);
    expect(opts[0].getAttribute('aria-selected')).toBe('true');
    expect(opts[1].getAttribute('aria-selected')).toBe('false');

    // 点击禁用项不会取消选中
    act(() => { opts[0].click(); });
    expect(opts[0].getAttribute('aria-selected')).toBe('true');

    // 点击第 2 项选中
    act(() => { opts[1].click(); });
    expect(opts[1].getAttribute('aria-selected')).toBe('true');

    // 点击同行 action 按钮不会影响 option 选中状态
    act(() => { container.querySelector('.del-btn').click(); });
    expect(onDelete).toHaveBeenCalledTimes(1);
    expect(opts[1].getAttribute('aria-selected')).toBe('true');

    // 键盘导航：从第 2 项 ArrowDown -> 第 3 项，Space 选中；ArrowDown 跳过禁用的第 1 项回到第 2 项
    act(() => {
      opts[1].focus();
      opts[1].dispatchEvent({ type: 'keydown', key: 'ArrowDown', bubbles: true });
    });
    expect(doc.activeElement).toBe(opts[2]);

    act(() => {
      opts[2].dispatchEvent({ type: 'keydown', key: ' ', bubbles: true });
    });
    expect(opts[2].getAttribute('aria-selected')).toBe('true');

    act(() => {
      opts[2].dispatchEvent({ type: 'keydown', key: 'ArrowDown', bubbles: true });
    });
    expect(doc.activeElement).toBe(opts[1]);

    act(() => {
      opts[1].dispatchEvent({ type: 'keydown', key: 'Enter', bubbles: true });
    });
    expect(opts[1].getAttribute('aria-selected')).toBe('false');

    act(() => {
      opts[1].dispatchEvent({ type: 'keydown', key: 'End', bubbles: true });
    });
    expect(doc.activeElement).toBe(opts[2]);

    act(() => {
      opts[2].dispatchEvent({ type: 'keydown', key: 'Home', bubbles: true });
    });
    expect(doc.activeElement).toBe(opts[1]);

    act(() => { root.unmount(); });
  });
});
