import { act } from 'react';
import { vi } from 'vitest';

class MiniNode {
  get value(): string {
    return (this as unknown as { __value?: string }).__value ?? '';
  }
  set value(v: string) {
    (this as unknown as { __value?: string }).__value = String(v);
  }
}

function MockHTMLElement() {}
function MockHTMLInputElement() {}
function MockHTMLTextAreaElement() {}
function MockHTMLIFrameElement() {}
function MockNode() {}
MockNode.ELEMENT_NODE = 1;
MockNode.TEXT_NODE = 3;

export interface MiniDomOptions {
  innerWidth?: number;
  innerHeight?: number;
  matchesMobile?: boolean;
}

export function installMiniDom(options: MiniDomOptions = {}) {
  const docCaptureListeners = new Map<string, Set<EventListener>>();
  const docBubbleListeners = new Map<string, Set<EventListener>>();
  const winCaptureListeners = new Map<string, Set<EventListener>>();
  const winBubbleListeners = new Map<string, Set<EventListener>>();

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
        const m = rest.match(/^\[([a-zA-Z0-9_-]+)(?:="([^"]*)")?\]/);
        if (!m) return false;
        if (m[2] === undefined) {
          if (!node.hasAttribute?.(m[1])) return false;
        } else if (node.getAttribute?.(m[1]) !== m[2]) {
          return false;
        }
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

  const createText = (text: string): any => ({
    nodeType: 3,
    nodeName: '#text',
    nodeValue: text,
    parentNode: null,
    ownerDocument: null as any,
    get textContent() {
      return this.nodeValue;
    },
    set textContent(v: string) {
      this.nodeValue = String(v);
    },
  });

  const createNode = (tagName: string): any => {
    const children: any[] = [];
    const attrs = new Map<string, string>();
    const elListeners = new Map<string, Set<(ev: any) => void>>();
    const styles = new Map<string, string>();
    const el: any = {
      nodeType: 1,
      tagName: tagName.toUpperCase(),
      nodeName: tagName.toUpperCase(),
      children,
      childNodes: children,
      parentNode: null,
      style: {
        setProperty(k: string, v: string) {
          styles.set(k, String(v));
        },
        removeProperty(k: string) {
          styles.delete(k);
        },
        getPropertyValue(k: string) {
          return styles.get(k) ?? '';
        },
      },
      ownerDocument: null as any,
      __value: '',
      scrollHeight: 200,
      scrollTop: 0,
      clientHeight: 200,
      get type() {
        return attrs.get('type') ?? (tagName.toLowerCase() === 'textarea' ? 'textarea' : 'text');
      },
      set type(v: string) {
        attrs.set('type', String(v));
      },
      get id() {
        return attrs.get('id') ?? '';
      },
      set id(v: string) {
        attrs.set('id', String(v));
      },
      get className() {
        return attrs.get('class') ?? '';
      },
      set className(v: string) {
        attrs.set('class', String(v));
      },
      get disabled() {
        return attrs.has('disabled') || Boolean(this._disabled);
      },
      set disabled(v: boolean) {
        this._disabled = Boolean(v);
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
      get firstChild() {
        return children[0] ?? null;
      },
      get lastChild() {
        return children[children.length - 1] ?? null;
      },
      get nextSibling() {
        if (!this.parentNode) return null;
        const idx = this.parentNode.children.indexOf(this);
        return idx >= 0 ? (this.parentNode.children[idx + 1] ?? null) : null;
      },
      setAttribute(name: string, value: string) {
        attrs.set(name, String(value));
      },
      getAttribute(name: string) {
        return attrs.get(name) ?? null;
      },
      removeAttribute(name: string) {
        attrs.delete(name);
      },
      hasAttribute(name: string) {
        return attrs.has(name);
      },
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
      remove() {
        this.parentNode?.removeChild(this);
      },
      contains(target: any): boolean {
        if (!target) return false;
        if (target === this) return true;
        return children.some((c) => c.contains?.(target));
      },
      addEventListener(type: string, fn: any) {
        if (!elListeners.has(type)) elListeners.set(type, new Set());
        elListeners.get(type)?.add(fn);
      },
      removeEventListener(type: string, fn: any) {
        elListeners.get(type)?.delete(fn);
      },
      attachEvent() {},
      detachEvent() {},
      dispatchEvent(ev: any) {
        ev.target = ev.target ?? this;
        ev.currentTarget = this;
        ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true; });
        ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true; });
        ev.stopImmediatePropagation = ev.stopImmediatePropagation ?? (() => {
          ev.cancelBubble = true;
          ev._immediateStopped = true;
        });
        ev.composedPath = () => {
          const path: any[] = [];
          let cur: any = this;
          while (cur) {
            path.push(cur);
            cur = cur.parentNode;
          }
          path.push(doc, win);
          return path;
        };
        let cur: any = this;
        while (cur && !ev.cancelBubble) {
          ev.currentTarget = cur;
          const set = cur.__listeners?.get(ev.type);
          if (set) {
            for (const fn of [...set]) {
              if (ev._immediateStopped) break;
              fn(ev);
            }
          }
          cur = cur.parentNode;
        }
        return !ev.defaultPrevented;
      },
      __listeners: elListeners,
      focus() {
        doc.activeElement = this;
      },
      scrollIntoView: vi.fn(),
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
    Object.setPrototypeOf(el, MiniNode.prototype);
    return el;
  };

  const doc: any = {
    nodeType: 9,
    oninput: null,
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
      const n = createText(text);
      n.ownerDocument = doc;
      return n;
    },
    createComment() {
      return { nodeType: 8, ownerDocument: doc, parentNode: null };
    },
    addEventListener(type: string, fn: EventListener, capture = false) {
      const map = capture ? docCaptureListeners : docBubbleListeners;
      if (!map.has(type)) map.set(type, new Set());
      map.get(type)?.add(fn);
    },
    removeEventListener(type: string, fn: EventListener, capture = false) {
      const map = capture ? docCaptureListeners : docBubbleListeners;
      map.get(type)?.delete(fn);
    },
    dispatchEvent(ev: any) {
      ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true; });
      ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true; });
      ev.stopImmediatePropagation = ev.stopImmediatePropagation ?? (() => {
        ev.cancelBubble = true;
        ev._immediateStopped = true;
      });
      for (const fn of [...(docCaptureListeners.get(ev.type) ?? [])]) {
        if (ev._immediateStopped) break;
        fn(ev);
      }
      if (!ev.cancelBubble && !ev._immediateStopped) {
        for (const fn of [...(docBubbleListeners.get(ev.type) ?? [])]) {
          if (ev._immediateStopped) break;
          fn(ev);
        }
      }
      return !ev.defaultPrevented;
    },
    getElementById(id: string) {
      return body.querySelector(`#${id}`);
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

  const mobileMatches = Boolean(options.matchesMobile);
  const win: any = {
    document: doc,
    innerWidth: options.innerWidth ?? (mobileMatches ? 375 : 1280),
    innerHeight: options.innerHeight ?? (mobileMatches ? 812 : 800),
    HTMLIFrameElement: MockHTMLIFrameElement,
    history: { pushState: vi.fn(), back: vi.fn() },
    addEventListener(type: string, fn: EventListener, capture = false) {
      const map = capture ? winCaptureListeners : winBubbleListeners;
      if (!map.has(type)) map.set(type, new Set());
      map.get(type)?.add(fn);
    },
    removeEventListener(type: string, fn: EventListener, capture = false) {
      const map = capture ? winCaptureListeners : winBubbleListeners;
      map.get(type)?.delete(fn);
    },
    dispatchEvent(ev: any) {
      ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true; });
      ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true; });
      ev.stopImmediatePropagation = ev.stopImmediatePropagation ?? (() => {
        ev.cancelBubble = true;
        ev._immediateStopped = true;
      });
      for (const fn of [...(winCaptureListeners.get(ev.type) ?? [])]) {
        if (ev._immediateStopped) break;
        fn(ev);
      }
      if (!ev.cancelBubble && !ev._immediateStopped) {
        for (const fn of [...(winBubbleListeners.get(ev.type) ?? [])]) {
          if (ev._immediateStopped) break;
          fn(ev);
        }
      }
      return !ev.defaultPrevented;
    },
    matchMedia: (query: string) => ({
      matches: mobileMatches && query.includes('768'),
      addEventListener() {},
      removeEventListener() {},
    }),
    getComputedStyle: () => ({}),
  };
  doc.defaultView = win;

  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('window', win);
  vi.stubGlobal('document', doc);
  vi.stubGlobal('HTMLElement', MockHTMLElement);
  vi.stubGlobal('HTMLInputElement', MockHTMLInputElement);
  vi.stubGlobal('HTMLTextAreaElement', MockHTMLTextAreaElement);
  vi.stubGlobal('HTMLIFrameElement', MockHTMLIFrameElement);
  vi.stubGlobal('Node', MockNode);
  vi.stubGlobal('CSS', { escape: (s: string) => s });
  vi.stubGlobal('requestAnimationFrame', (cb: () => void) => {
    cb();
    return 0;
  });

  return {
    doc,
    win,
    body,
    cleanup: () => {
      vi.unstubAllGlobals();
    },
  };
}

export async function flushPromises(ticks = 6): Promise<void> {
  for (let i = 0; i < ticks; i += 1) {
    await act(async () => {
      await Promise.resolve();
    });
  }
}

export function setMiniInputValue(el: any, nextValue: string): void {
  const protoDesc = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el), 'value');
  act(() => {
    el.dispatchEvent({ type: 'focusin', bubbles: true, target: el });
    if (protoDesc?.set) protoDesc.set.call(el, nextValue);
    else el.value = nextValue;
    el.dispatchEvent({ type: 'input', bubbles: true, target: el });
    el.dispatchEvent({ type: 'keyup', bubbles: true, target: el });
    el.dispatchEvent({ type: 'change', bubbles: true, target: el });
    el.dispatchEvent({ type: 'focusout', bubbles: true, target: el });
  });
}
