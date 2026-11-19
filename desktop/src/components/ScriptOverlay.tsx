import { forwardRef, useEffect, useImperativeHandle, useMemo, useRef, useState } from 'react';
import { buildFrameDocument, hitRectsToClipPath, loadFrameRuntime, type HitRect } from '../lib/cardFrames';
import { handleFrameProtocolMessage, type FrameBridgeHandlers } from './CardFrame';
import type { FrameRuntime, ScriptLayerScript } from '../types';

export interface ScriptOverlayHandle {
  clickButton: (script: string, name: string) => void;
  emitEvent: (name: string, ...args: unknown[]) => void;
}

export interface ScriptButtonItem {
  script: string;
  name: string;
}

interface Props {
  chatId: string;
  profileId?: string;
  data: Record<string, unknown>;
  messageIndex: number;
  scripts: ScriptLayerScript[];
  visible?: boolean;
  onButtonsChange?: (buttons: ScriptButtonItem[]) => void;
  onSend?: (text: string, trigger: boolean) => void;
  onInput?: (text: string) => void;
  onTrigger?: () => void;
  onSetMessage?: (index: number, text?: string, swipe?: number) => void;
  onMutated?: () => void;
  notify?: (message: string) => void;
}

let overlayCounter = 1;

export const ScriptOverlay = forwardRef<ScriptOverlayHandle, Props>(function ScriptOverlay(
  {
    chatId,
    profileId,
    data,
    messageIndex,
    scripts,
    visible = true,
    onButtonsChange,
    onSend,
    onInput,
    onTrigger,
    onSetMessage,
    onMutated,
    notify,
  },
  ref,
) {
  const iframeRef = useRef<HTMLIFrameElement | null>(null);
  const frameId = useMemo(() => `sl-${overlayCounter++}`, []);
  const [runtime, setRuntime] = useState<FrameRuntime | null>(null);
  const [rects, setRects] = useState<HitRect[]>([]);
  const initialDataRef = useRef<Record<string, unknown>>({ ...data, messageId: messageIndex });
  const lastSnapshotRef = useRef<string>('');
  const handlersRef = useRef<FrameBridgeHandlers>({});
  handlersRef.current = {
    chatId,
    profileId,
    readOnly: false,
    onHit: setRects,
    onButtons: onButtonsChange,
    onSend,
    onInput,
    onTrigger,
    onSetMessage,
    onMutated,
    notify,
  };

  useImperativeHandle(
    ref,
    () => ({
      clickButton(script: string, name: string) {
        iframeRef.current?.contentWindow?.postMessage(
          { __gorpHost: frameId, kind: 'button', script, name },
          '*',
        );
      },
      emitEvent(name: string, ...args: unknown[]) {
        iframeRef.current?.contentWindow?.postMessage(
          { __gorpHost: frameId, kind: 'event', name, args },
          '*',
        );
      },
    }),
    [frameId],
  );

  useEffect(() => {
    let alive = true;
    void loadFrameRuntime().then((loaded) => {
      if (alive) setRuntime(loaded);
    });
    return () => { alive = false; };
  }, []);

  const scriptsKey = useMemo(() => JSON.stringify(scripts), [scripts]);
  useEffect(() => {
    initialDataRef.current = { ...data, messageId: messageIndex };
    setRects([]);
  }, [chatId, scriptsKey]);

  const srcDoc = useMemo(() => {
    if (!runtime || scripts.length === 0) return '';
    return buildFrameDocument({
      html: '',
      data: initialDataRef.current,
      scripts: runtime.scripts,
      frameId,
      helpers: scripts,
      layer: runtime.layer,
    });
  }, [runtime, scriptsKey, frameId]);

  useEffect(() => {
    const payload = { ...data, messageId: messageIndex };
    const serialized = JSON.stringify(payload);
    if (serialized === lastSnapshotRef.current) return;
    lastSnapshotRef.current = serialized;
    iframeRef.current?.contentWindow?.postMessage(
      { __gorpHost: frameId, kind: 'update', payload },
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

  if (!srcDoc || scripts.length === 0) return null;
  const clipPath = hitRectsToClipPath(rects);

  return (
    <iframe
      ref={iframeRef}
      title="酒馆助手脚本层"
      className="script-overlay-frame"
      sandbox="allow-scripts"
      referrerPolicy="no-referrer"
      srcDoc={srcDoc}
      style={{
        display: visible ? 'block' : 'none',
        pointerEvents: rects.length > 0 ? 'auto' : 'none',
        clipPath,
      }}
    />
  );
});
