import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { __resetBackStackForTest, pushBackHandler, pushEscapeHandler } from './backStack';

describe('backStack (Android/Mobile LIFO system back)', () => {
  const listeners = new Map<string, Set<() => void>>();
  let pushStateMock: ReturnType<typeof vi.fn>;
  let backMock: ReturnType<typeof vi.fn>;
  const origWindow = globalThis.window;

  beforeEach(() => {
    listeners.clear();
    pushStateMock = vi.fn();
    backMock = vi.fn();
    vi.stubGlobal('window', {
      addEventListener: (type: string, fn: () => void) => {
        if (!listeners.has(type)) listeners.set(type, new Set());
        listeners.get(type)!.add(fn);
      },
      removeEventListener: (type: string, fn: () => void) => {
        listeners.get(type)?.delete(fn);
      },
      dispatchEvent: (event: { type: string }) => {
        for (const fn of listeners.get(event.type) ?? []) fn();
        return true;
      },
      history: {
        pushState: pushStateMock,
        back: backMock,
      },
    });
    __resetBackStackForTest();
  });

  afterEach(() => {
    __resetBackStackForTest();
    if (origWindow === undefined) {
      vi.unstubAllGlobals();
    } else {
      vi.stubGlobal('window', origWindow);
    }
  });

  it('pops layers in LIFO order on popstate and re-arms sentinel while stack is non-empty', async () => {
    const calls: string[] = [];

    const offChat = pushBackHandler(() => {
      calls.push('chat');
      offChat();
    });
    const offSettings = pushBackHandler(() => {
      calls.push('settings');
      offSettings();
    });
    const offSubpage = pushBackHandler(() => {
      calls.push('subpage');
      offSubpage();
    });

    // Only one sentinel pushed regardless of 3 layers
    expect(pushStateMock).toHaveBeenCalledTimes(1);

    // 1st back -> pops subpage, re-arms sentinel
    window.dispatchEvent({ type: 'popstate' } as Event);
    await Promise.resolve();
    expect(calls).toEqual(['subpage']);
    expect(pushStateMock).toHaveBeenCalledTimes(2);

    // 2nd back -> pops settings, re-arms sentinel
    window.dispatchEvent({ type: 'popstate' } as Event);
    await Promise.resolve();
    expect(calls).toEqual(['subpage', 'settings']);
    expect(pushStateMock).toHaveBeenCalledTimes(3);

    // 3rd back -> pops chat, stack now empty so sentinel is NOT re-armed
    window.dispatchEvent({ type: 'popstate' } as Event);
    await Promise.resolve();
    expect(calls).toEqual(['subpage', 'settings', 'chat']);
    expect(pushStateMock).toHaveBeenCalledTimes(3);
  });

  it('Esc closes only the topmost panel and stops the event from reaching others', () => {
    const calls: string[] = [];
    const event = {
      key: 'Escape',
      preventDefault: vi.fn(),
      stopPropagation: vi.fn(),
      stopImmediatePropagation: vi.fn(),
    };
    const pressEsc = () => {
      for (const fn of listeners.get('keydown') ?? []) {
        (fn as unknown as (evt: typeof event) => void)(event);
      }
    };

    const offChat = pushEscapeHandler(() => calls.push('chat'));
    const offSettings = pushEscapeHandler(() => calls.push('settings'));
    pressEsc();
    expect(calls).toEqual(['settings']);
    expect(event.stopImmediatePropagation).toHaveBeenCalled();

    offSettings();
    pressEsc();
    expect(calls).toEqual(['settings', 'chat']);

    // 栈空了以后 Esc 不再有副作用
    offChat();
    pressEsc();
    expect(calls).toEqual(['settings', 'chat']);
  });

  it('Esc yields when event is already defaultPrevented or a native modal <dialog> is open', () => {
    const calls: string[] = [];
    const offSettings = pushEscapeHandler(() => calls.push('settings'));

    const preventedEvent = {
      key: 'Escape',
      defaultPrevented: true,
      preventDefault: vi.fn(),
      stopPropagation: vi.fn(),
      stopImmediatePropagation: vi.fn(),
    };
    for (const fn of listeners.get('keydown') ?? []) {
      (fn as unknown as (evt: typeof preventedEvent) => void)(preventedEvent);
    }
    expect(calls).toEqual([]);

    vi.stubGlobal('document', {
      querySelector: (sel: string) => (sel === 'dialog:modal' ? ({ tagName: 'DIALOG' }) : null),
    });
    const modalEvent = {
      key: 'Escape',
      defaultPrevented: false,
      preventDefault: vi.fn(),
      stopPropagation: vi.fn(),
      stopImmediatePropagation: vi.fn(),
    };
    for (const fn of listeners.get('keydown') ?? []) {
      (fn as unknown as (evt: typeof modalEvent) => void)(modalEvent);
    }
    expect(calls).toEqual([]);
    expect(modalEvent.preventDefault).not.toHaveBeenCalled();

    offSettings();
  });
});
