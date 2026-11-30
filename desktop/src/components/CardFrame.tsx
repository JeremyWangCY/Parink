import { memo, useEffect, useMemo, useRef, useState } from 'react';
import { api } from '../lib/api';
import { buildFrameDocument, loadFrameRuntime, type HitRect } from '../lib/cardFrames';
import type { FrameRuntime } from '../types';

/** 轻量 FNV-1a 内容签名：HTML 未变化时稳定复用于 iframe 保活与缓存。 */
export function hashHtmlSignature(html: string): string {
  let hash = 0x811c9dc5;
  for (let i = 0; i < html.length; i += 1) {
    hash ^= html.charCodeAt(i);
    hash = Math.imul(hash, 0x01000193);
  }
  return `h${(hash >>> 0).toString(36)}-${html.length}`;
}

const MIN_HEIGHT = 24;
const MAX_HEIGHT = 4000;
const MUTATING_METHODS = new Set([
  'replaceVariables',
  'replaceWorldbook',
  'createWorldbook',
  'deleteWorldbook',
  'rebindCharWorldbooks',
]);

let seqCounter = 1;
const toastMemory = { text: '', at: 0 };

interface AudioSlot {
  el: HTMLAudioElement;
  url: string;
  pendingPlay: boolean;
}
const audioSlots = new Map<string, AudioSlot>();
let gestureHooked = false;

function ensureGestureResume(): void {
  if (gestureHooked || typeof window === 'undefined') return;
  gestureHooked = true;
  const resume = () => {
    for (const slot of audioSlots.values()) {
      if (slot.pendingPlay && slot.url) {
        slot.pendingPlay = false;
        void slot.el.play().catch(() => { slot.pendingPlay = true; });
      }
    }
  };
  window.addEventListener('pointerdown', resume, { passive: true });
  window.addEventListener('keydown', resume, { passive: true });
}

function getAudioSlot(channel: string): AudioSlot | null {
  if (typeof Audio === 'undefined') return null;
  const key = channel === 'ambient' ? 'ambient' : 'bgm';
  let slot = audioSlots.get(key);
  if (!slot) {
    const el = new Audio();
    el.preload = 'auto';
    el.loop = key === 'bgm';
    slot = { el, url: '', pendingPlay: false };
    audioSlots.set(key, slot);
  }
  return slot;
}

export function stopAllFrameAudio(): void {
  for (const slot of audioSlots.values()) {
    slot.pendingPlay = false;
    slot.el.pause();
    slot.el.currentTime = 0;
  }
}

function handleFrameAudio(msg: Record<string, unknown>): void {
  const action = typeof msg.action === 'string' ? msg.action.toLowerCase() : '';
  const channel = typeof msg.channel === 'string' ? msg.channel.toLowerCase() : 'bgm';
  const slot = getAudioSlot(channel);
  if (!slot) return;
  if (action === 'select') {
    const rawUrl = typeof msg.url === 'string' ? msg.url.trim() : '';
    if (!/^https?:\/\//i.test(rawUrl)) return;
    if (slot.url !== rawUrl) {
      slot.url = rawUrl;
      slot.el.src = rawUrl;
    }
  } else if (action === 'mode') {
    const mode = typeof msg.mode === 'string' ? msg.mode.toLowerCase() : '';
    slot.el.loop = mode === 'single' || mode === 'repeat' || mode === 'loop';
  } else if (action === 'play') {
    if (!slot.url) return;
    ensureGestureResume();
    slot.pendingPlay = false;
    void slot.el.play().then(() => {
      console.info(`[Parink Audio] playing ${channel}: ${slot.url}`);
    }).catch((err: unknown) => {
      slot.pendingPlay = true;
      console.warn(`[Parink Audio] deferred ${channel} until gesture:`, err instanceof Error ? err.message : String(err));
    });
  } else if (action === 'pause') {
    slot.pendingPlay = false;
    slot.el.pause();
  } else if (action === 'stop') {
    slot.pendingPlay = false;
    slot.el.pause();
    slot.el.currentTime = 0;
  } else if (action === 'volume') {
    const vol = Number(msg.volume);
    if (Number.isFinite(vol)) {
      slot.el.volume = Math.max(0, Math.min(1, vol > 1 ? vol / 100 : vol));
    }
  }
}

export interface FrameBridgeHandlers {
  chatId?: string;
  profileId?: string;
  readOnly?: boolean;
  onResize?: (height: number) => void;
  onSend?: (text: string, trigger: boolean) => void;
  onInput?: (text: string) => void;
  onTrigger?: () => void;
  onSetMessage?: (index: number, text?: string, swipe?: number) => void;
  onHit?: (rects: HitRect[]) => void;
  onButtons?: (buttons: Array<{ script: string; name: string }>) => void;
  onMutated?: () => void;
  notify?: (message: string) => void;
}

/** 处理来自 `<iframe sandbox="allow-scripts">` 的协议消息（严格校验证件源与 frameId）。 */
export function handleFrameProtocolMessage(
  iframe: HTMLIFrameElement | null,
  frameId: string,
  ev: MessageEvent,
  handlers: FrameBridgeHandlers,
): void {
  if (!iframe || ev.source !== iframe.contentWindow) return;
  const envelope = ev.data as { __parinkFrame?: unknown; raw?: unknown } | null;
  if (!envelope || envelope.__parinkFrame !== frameId || typeof envelope.raw !== 'string') return;
  let msg: Record<string, unknown>;
  try {
    msg = JSON.parse(envelope.raw) as Record<string, unknown>;
  } catch {
    return;
  }
  const kind = typeof msg.type === 'string' ? msg.type : '';
  if (kind === 'resize') {
    const rawH = typeof msg.height === 'number' ? msg.height : Number(msg.height);
    if (Number.isFinite(rawH)) {
      handlers.onResize?.(Math.min(MAX_HEIGHT, Math.max(MIN_HEIGHT, Math.ceil(rawH))));
    }
    return;
  }
  if (handlers.readOnly) return;

  switch (kind) {
    case 'send':
      handlers.onSend?.(typeof msg.text === 'string' ? msg.text : '', Boolean(msg.trigger));
      break;
    case 'input':
      handlers.onInput?.(typeof msg.text === 'string' ? msg.text : '');
      break;
    case 'trigger':
      handlers.onTrigger?.();
      break;
    case 'setMessage':
      if (typeof msg.id === 'number') {
        handlers.onSetMessage?.(
          msg.id,
          typeof msg.text === 'string' ? msg.text : undefined,
          typeof msg.swipe === 'number' ? msg.swipe : undefined,
        );
      }
      break;
    case 'hit':
      if (Array.isArray(msg.rects)) {
        handlers.onHit?.(
          msg.rects.map((item) => {
            const obj = (item ?? {}) as Record<string, unknown>;
            return {
              x: Number(obj.x) || 0,
              y: Number(obj.y) || 0,
              w: Number(obj.w) || 0,
              h: Number(obj.h) || 0,
            };
          }),
        );
      }
      break;
    case 'buttons':
      if (Array.isArray(msg.list)) {
        const list = msg.list
          .map((item) => {
            const obj = (item ?? {}) as Record<string, unknown>;
            const script = typeof obj.script === 'string' ? obj.script : '';
            const name = typeof obj.name === 'string' ? obj.name : '';
            return script && name ? { script, name } : null;
          })
          .filter((item): item is { script: string; name: string } => item !== null);
        handlers.onButtons?.(list);
      }
      break;
    case 'toast': {
      const rawText = typeof msg.text === 'string' ? msg.text.slice(0, 200) : '';
      const now = Date.now();
      if (rawText && (rawText !== toastMemory.text || now - toastMemory.at > 2000)) {
        toastMemory.text = rawText;
        toastMemory.at = now;
        handlers.notify?.(rawText);
      }
      break;
    }
    case 'audio':
      handleFrameAudio(msg);
      break;
    case 'call': {
      const callId = typeof msg.id === 'number' ? msg.id : null;
      const method = typeof msg.method === 'string' ? msg.method : '';
      const args = (msg.args && typeof msg.args === 'object' ? msg.args : {}) as Record<string, unknown>;
      if (callId === null || !method) return;
      const replyToFrame = (ok: boolean, value: unknown) => {
        iframe.contentWindow?.postMessage(
          { __parinkHost: frameId, kind: 'reply', id: callId, ok, value },
          '*',
        );
      };
      if (!handlers.chatId || typeof api.frameCall !== 'function') {
        replyToFrame(false, '宿主不可用');
        return;
      }
      void api
        .frameCall(handlers.chatId, handlers.profileId ?? '', method, args)
        .then((res) => {
          replyToFrame(true, res);
          if (MUTATING_METHODS.has(method)) handlers.onMutated?.();
        })
        .catch((err) => {
          replyToFrame(false, err instanceof Error ? err.message : String(err));
        });
      break;
    }
  }
}

interface Props {
  html: string;
  title?: string;
  chatId?: string;
  profileId?: string;
  data?: Record<string, unknown> | null;
  messageIndex?: number;
  readOnly?: boolean;
  expanded?: boolean;
  onClippedChange?: (clipped: boolean) => void;
  onSend?: (text: string, trigger: boolean) => void;
  onInput?: (text: string) => void;
  onTrigger?: () => void;
  onSetMessage?: (index: number, text?: string, swipe?: number) => void;
  onMutated?: () => void;
  notify?: (message: string) => void;
}

export const CardFrame = memo(function CardFrame({
  html,
  title = '卡片 HTML 面板',
  chatId,
  profileId,
  data,
  messageIndex = 0,
  readOnly = false,
  expanded = false,
  onClippedChange,
  onSend,
  onInput,
  onTrigger,
  onSetMessage,
  onMutated,
  notify,
}: Props) {
  const iframeRef = useRef<HTMLIFrameElement | null>(null);
  const frameId = useMemo(() => `cf-${seqCounter++}`, []);
  const htmlSig = useMemo(() => hashHtmlSignature(html), [html]);
  const [runtime, setRuntime] = useState<FrameRuntime | null>(null);
  const [height, setHeight] = useState<number>(120);
  const initialDataRef = useRef<Record<string, unknown>>({ ...(data ?? {}), messageId: messageIndex });
  const lastSnapshotRef = useRef<string>('');
  const handlersRef = useRef<FrameBridgeHandlers>({});
  handlersRef.current = {
    chatId,
    profileId,
    readOnly,
    onResize: (nextH) => {
      setHeight(nextH);
      onClippedChange?.(nextH > 560);
    },
    onSend,
    onInput,
    onTrigger,
    onSetMessage,
    onMutated,
    notify,
  };

  useEffect(() => {
    let alive = true;
    void loadFrameRuntime().then((loaded) => {
      if (alive) setRuntime(loaded);
    });
    return () => { alive = false; };
  }, []);

  const srcDoc = useMemo(() => {
    if (!runtime) return '';
    return buildFrameDocument({
      html,
      data: initialDataRef.current,
      scripts: runtime.scripts,
      frameId,
    });
    // 依赖 htmlSig（内容签名）而非松散父引用，确保 HTML 源码不变时不重建 iframe 文档。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [htmlSig, runtime, frameId]);

  useEffect(() => {
    const payload = { ...(data ?? {}), messageId: messageIndex };
    const serialized = JSON.stringify(payload);
    if (serialized === lastSnapshotRef.current) return;
    lastSnapshotRef.current = serialized;
    iframeRef.current?.contentWindow?.postMessage(
      { __parinkHost: frameId, kind: 'update', payload },
      '*',
    );
  }, [data, messageIndex, frameId]);

  useEffect(() => {
    const onMessage = (ev: MessageEvent) => {
      handleFrameProtocolMessage(iframeRef.current, frameId, ev, handlersRef.current);
    };
    window.addEventListener('message', onMessage);
    return () => window.removeEventListener('message', onMessage);
  }, [frameId]);

  const effectiveHeight = expanded ? Math.max(height, 420) : Math.min(height, 560);

  return (
    <iframe
      ref={iframeRef}
      title={title}
      data-html-sig={htmlSig}
      sandbox="allow-scripts"
      referrerPolicy="no-referrer"
      srcDoc={srcDoc || '<!doctype html><html><body></body></html>'}
      style={{ height: `${effectiveHeight}px`, background: 'transparent', colorScheme: 'normal' }}
    />
  );
}, (prev, next) => (
  prev.html === next.html
  && prev.title === next.title
  && prev.chatId === next.chatId
  && prev.profileId === next.profileId
  && prev.messageIndex === next.messageIndex
  && prev.readOnly === next.readOnly
  && prev.expanded === next.expanded
  && prev.data === next.data
));
