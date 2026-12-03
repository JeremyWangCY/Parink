import { type RefObject, useEffect, useRef } from 'react';

interface BackEntry {
  id: number;
  onBack: () => void;
}

const stack: BackEntry[] = [];
let nextId = 1;
let sentinelActive = false;
let ignoringPop = false;
let cleanupTimer: ReturnType<typeof setTimeout> | null = null;
let initializedWindow: Window | null = null;

function hasHistoryApi(): boolean {
  return (
    typeof window !== 'undefined'
    && typeof window.addEventListener === 'function'
    && typeof window.history?.pushState === 'function'
    && typeof window.history?.back === 'function'
  );
}

function ensureInitialized() {
  if (!hasHistoryApi() || initializedWindow === window) return;
  initializedWindow?.removeEventListener?.('popstate', handlePopState);
  initializedWindow = window;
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
let escapeBoundWindow: Window | null = null;

export function supportsNativeDialogModal(): boolean {
  return (
    typeof HTMLDialogElement !== 'undefined'
    && typeof HTMLDialogElement.prototype.showModal === 'function'
  );
}

export function supportsDialogClosedBy(): boolean {
  return (
    typeof HTMLDialogElement !== 'undefined'
    && 'closedBy' in HTMLDialogElement.prototype
  );
}

function hasOpenNativeModalDialog(): boolean {
  if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return false;
  try {
    return document.querySelector('dialog:modal') !== null;
  } catch {
    return false;
  }
}

function handleEscapeKey(event: KeyboardEvent) {
  if (event.key !== 'Escape' || event.defaultPrevented) return;
  // Top-layer native modal <dialog> (opened via showModal()) handles Escape via its native cancel event.
  if (hasOpenNativeModalDialog()) return;
  const top = escapeStack[escapeStack.length - 1];
  if (!top) return;
  // 只让最上层面板关闭，避免一次 Esc 连关两层；同时压住全局监听。
  event.preventDefault();
  event.stopPropagation();
  event.stopImmediatePropagation();
  top.run();
}

function bindEscapeListener() {
  if (!hasHistoryApi() || escapeBoundWindow === window) return;
  escapeBoundWindow?.removeEventListener?.('keydown', handleEscapeKey, true);
  window.addEventListener('keydown', handleEscapeKey, true);
  escapeBoundWindow = window;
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

interface ModalDialogOptions {
  initialFocusRef?: RefObject<HTMLElement | null>;
  lightDismiss?: boolean;
}

/**
 * 原生 `<dialog>` 模态协调 Hook：
 * - 浏览器支持 `showModal()` 时走 top-layer 原生模态（含 `cancel`/`close`、`closedby="any"` 与焦点归还），
 *   仅在 `<dialog>` 冒泡阶段阻止 Esc 穿透到 App 级全局监听；
 * - 缺少 `closedBy` 的旧引擎/Safari/测试环境补 pointerdown+pointerup 外部点击轻关闭；
 * - 缺少 `showModal()` 的单测环境（MiniDom/jsdom）平滑降级到 `open` 属性 + `useEscapeKey` + 手动焦点归还；
 * - 始终接入 `useBackHandler` 以维持移动端多级 `history.back()` 栈。
 */
export function useModalDialog(
  dialogRef: RefObject<HTMLDialogElement | null>,
  open: boolean,
  onDismiss: () => void,
  options: ModalDialogOptions = {},
): { closeDialog: () => void; dismiss: () => void } {
  const { initialFocusRef, lightDismiss = true } = options;
  const onDismissRef = useRef(onDismiss);
  onDismissRef.current = onDismiss;
  const closingProgrammaticallyRef = useRef(false);
  const previousFocusRef = useRef<HTMLElement | null>(null);
  const nativeModal = supportsNativeDialogModal();

  const closeDialog = () => {
    const dialog = dialogRef.current;
    if (dialog) {
      if (typeof dialog.close === 'function') {
        if (dialog.open) {
          // HTML 规范中原生 close 事件按异步任务派发，不能在 finally 同步清空，
          // 交由 onCloseEvent 消费（或在下次重新打开时重置），避免连续开关误触发 onDismiss。
          closingProgrammaticallyRef.current = true;
          dialog.close();
        }
      } else {
        dialog.removeAttribute('open');
      }
      if ('returnValue' in dialog) {
        dialog.returnValue = '';
      }
    }
    if (!nativeModal && previousFocusRef.current) {
      const prev = previousFocusRef.current;
      previousFocusRef.current = null;
      prev.focus?.();
    }
  };

  const dismiss = () => {
    closeDialog();
    onDismissRef.current();
  };

  useBackHandler(open, dismiss);
  useEscapeKey(open && !nativeModal, dismiss);

  useEffect(() => {
    if (!open) return;
    const dialog = dialogRef.current;
    if (!dialog) return;

    previousFocusRef.current = typeof document !== 'undefined'
      ? (document.activeElement as HTMLElement | null)
      : null;

    closingProgrammaticallyRef.current = false;
    const canShowModal = typeof dialog.showModal === 'function';
    if (canShowModal) {
      if (!dialog.open) dialog.showModal();
    } else {
      dialog.setAttribute('open', '');
    }
    initialFocusRef?.current?.focus?.();

    const onCancelEvent = (event: Event) => {
      event.preventDefault();
      dismiss();
    };
    const onCloseEvent = () => {
      if ('returnValue' in dialog) dialog.returnValue = '';
      if (closingProgrammaticallyRef.current) {
        closingProgrammaticallyRef.current = false;
        return;
      }
      if (!nativeModal && previousFocusRef.current) {
        const prev = previousFocusRef.current;
        previousFocusRef.current = null;
        prev.focus?.();
      }
      onDismissRef.current();
    };
    const onDialogKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        // 阻止 Esc 冒泡到 App 全局监听，同时不调用 preventDefault，保留浏览器原生 CloseWatcher。
        event.stopPropagation();
      }
    };

    dialog.addEventListener('cancel', onCancelEvent);
    dialog.addEventListener('close', onCloseEvent);
    if (canShowModal) {
      dialog.addEventListener('keydown', onDialogKeyDown);
    }

    const usePointerFallback = lightDismiss && !supportsDialogClosedBy();
    let pressedOutside = false;
    const isOutside = (event: PointerEvent) => {
      if (event.target !== dialog) return false;
      const rect = dialog.getBoundingClientRect();
      return (
        event.clientX < rect.left
        || event.clientX > rect.right
        || event.clientY < rect.top
        || event.clientY > rect.bottom
      );
    };
    const onPointerDown = (event: PointerEvent) => {
      pressedOutside = isOutside(event);
    };
    const onPointerUp = (event: PointerEvent) => {
      const shouldClose = pressedOutside && isOutside(event);
      pressedOutside = false;
      if (shouldClose) dismiss();
    };
    if (usePointerFallback) {
      dialog.addEventListener('pointerdown', onPointerDown);
      dialog.addEventListener('pointerup', onPointerUp);
    }

    return () => {
      dialog.removeEventListener('cancel', onCancelEvent);
      dialog.removeEventListener('close', onCloseEvent);
      if (canShowModal) {
        dialog.removeEventListener('keydown', onDialogKeyDown);
      }
      if (usePointerFallback) {
        dialog.removeEventListener('pointerdown', onPointerDown);
        dialog.removeEventListener('pointerup', onPointerUp);
      }
      closeDialog();
    };
  }, [open, lightDismiss]);

  return { closeDialog, dismiss };
}

/** 仅用于单测重置内部状态。 */
export function __resetBackStackForTest(): void {
  stack.length = 0;
  escapeStack.length = 0;
  if (escapeBoundWindow) {
    escapeBoundWindow.removeEventListener?.('keydown', handleEscapeKey, true);
    escapeBoundWindow = null;
  }
  if (initializedWindow) {
    initializedWindow.removeEventListener?.('popstate', handlePopState);
    initializedWindow = null;
  }
  sentinelActive = false;
  ignoringPop = false;
  if (cleanupTimer !== null) {
    clearTimeout(cleanupTimer);
    cleanupTimer = null;
  }
}
