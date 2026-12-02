import { useEffect, useRef } from 'react';

interface BackEntry {
  id: number;
  onBack: () => void;
}

const stack: BackEntry[] = [];
let nextId = 1;
let sentinelActive = false;
let ignoringPop = false;
let cleanupTimer: ReturnType<typeof setTimeout> | null = null;
let initialized = false;

function hasHistoryApi(): boolean {
  return (
    typeof window !== 'undefined'
    && typeof window.addEventListener === 'function'
    && typeof window.history?.pushState === 'function'
    && typeof window.history?.back === 'function'
  );
}

function ensureInitialized() {
  if (initialized || !hasHistoryApi()) return;
  initialized = true;
  window.addEventListener('popstate', handlePopState);
}

function armSentinel() {
  if (!hasHistoryApi() || sentinelActive) return;
  if (cleanupTimer !== null) {
    clearTimeout(cleanupTimer);
    cleanupTimer = null;
  }
  try {
    window.history.pushState({ __parinkBackSentinel: true }, '');
    sentinelActive = true;
  } catch {
    // 某些受限环境禁止 pushState，忽略即可
  }
}

function scheduleDisarmIfEmpty() {
  if (!hasHistoryApi()) return;
  if (cleanupTimer !== null) clearTimeout(cleanupTimer);
  cleanupTimer = setTimeout(() => {
    cleanupTimer = null;
    if (stack.length === 0 && sentinelActive) {
      sentinelActive = false;
      ignoringPop = true;
      try {
        window.history.back();
      } catch {
        ignoringPop = false;
      }
    }
  }, 0);
}

function handlePopState() {
  if (ignoringPop) {
    ignoringPop = false;
    return;
  }
  sentinelActive = false;
  const top = stack[stack.length - 1];
  if (!top) return;
  // 先触发顶层回调，再在下一微任务根据剩余栈深度决定是否重新武装哨兵
  top.onBack();
  queueMicrotask(() => {
    if (stack.length > 0 && !sentinelActive) {
      armSentinel();
    }
  });
}

/** 注册一个返回处理器（LIFO 栈），并同步维护单哨兵 history 记录，供 Android 系统返回手势/按键逐层回退。 */
export function pushBackHandler(onBack: () => void): () => void {
  ensureInitialized();
  const id = nextId++;
  const entry: BackEntry = { id, onBack };
  stack.push(entry);
  armSentinel();
  return () => {
    const index = stack.findIndex((item) => item.id === id);
    if (index >= 0) stack.splice(index, 1);
    if (stack.length === 0) {
      scheduleDisarmIfEmpty();
    }
  };
}

/** React Hook：在 active 为 true 时把返回回调压入系统返回栈。 */
export function useBackHandler(active: boolean, onBack: () => void): void {
  const cbRef = useRef(onBack);
  cbRef.current = onBack;

  useEffect(() => {
    if (!active) return;
    return pushBackHandler(() => cbRef.current());
  }, [active]);
}

interface EscapeEntry {
  id: number;
  run: () => void;
}

const escapeStack: EscapeEntry[] = [];
let escapeBound = false;

function handleEscapeKey(event: KeyboardEvent) {
  if (event.key !== 'Escape') return;
  const top = escapeStack[escapeStack.length - 1];
  if (!top) return;
  // 只让最上层面板关闭，避免一次 Esc 连关两层；同时压住全局监听。
  event.preventDefault();
  event.stopPropagation();
  event.stopImmediatePropagation();
  top.run();
}

function bindEscapeListener() {
  if (escapeBound || !hasHistoryApi()) return;
  window.addEventListener('keydown', handleEscapeKey, true);
  escapeBound = true;
}

/**
 * 注册一个 Esc 处理器（LIFO 栈）：Esc 只触发最上层。
 * 模态面板要同时用 `useBackHandler` 与 `useEscapeKey`，系统返回键与 Esc 才能各自生效。
 */
export function pushEscapeHandler(onEscape: () => void): () => void {
  bindEscapeListener();
  const id = nextId++;
  escapeStack.push({ id, run: onEscape });
  return () => {
    const index = escapeStack.findIndex((item) => item.id === id);
    if (index >= 0) escapeStack.splice(index, 1);
  };
}

/** React Hook：在 active 为 true 时让 Esc 触发回调（只在最上层生效）。 */
export function useEscapeKey(active: boolean, onEscape: () => void): void {
  const cbRef = useRef(onEscape);
  cbRef.current = onEscape;

  useEffect(() => {
    if (!active) return;
    return pushEscapeHandler(() => cbRef.current());
  }, [active]);
}

/** 仅用于单测重置内部状态。 */
export function __resetBackStackForTest(): void {
  stack.length = 0;
  escapeStack.length = 0;
  if (escapeBound && typeof window !== 'undefined') {
    window.removeEventListener?.('keydown', handleEscapeKey, true);
  }
  escapeBound = false;
  sentinelActive = false;
  ignoringPop = false;
  initialized = false;
  if (cleanupTimer !== null) {
    clearTimeout(cleanupTimer);
    cleanupTimer = null;
  }
}
