import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { ChevronLeft, ChevronRight, LoaderCircle } from './icons';
import { MessageContent } from './MessageContent';
import { api } from '../lib/api';
import { useBackHandler } from '../lib/backStack';
import type { CharacterCard, Illustration, Message } from '../types';

const PAGE_SIZE = 30;
type Cursor = { kind: 'target' | 'before' | 'from'; seq: number };

type PageState = {
  cursor: Cursor;
  messages: Message[];
  error: boolean;
  hasPrev: boolean;
  hasNext: boolean;
};

export function HistoryReader({ target, card, latestSeq, displayRegexScripts, illustrationsByMsg, onClose }: {
  target: Message;
  card: CharacterCard;
  latestSeq: number;
  displayRegexScripts?: Record<string, unknown>[] | null;
  illustrationsByMsg: Map<number, Illustration[]>;
  onClose: () => void;
}) {
  const [cursor, setCursor] = useState<Cursor>({ kind: 'target', seq: target.seq });
  const [page, setPage] = useState<PageState | null>(null);
  const [rendered, setRendered] = useState<Record<string, string>>({});
  const list = useRef<HTMLDivElement>(null);
  const close = useRef<HTMLButtonElement>(null);
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;
  const pageRef = useRef<PageState | null>(null);
  pageRef.current = page;
  const current = page?.cursor === cursor ? page : null;
  useBackHandler(true, onClose);
  useEffect(() => { close.current?.focus(); }, []);
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      event.preventDefault();
      event.stopPropagation();
      event.stopImmediatePropagation();
      onCloseRef.current();
    };
    window.addEventListener('keydown', onKey, true);
    return () => window.removeEventListener('keydown', onKey, true);
  }, []);
  useEffect(() => {
    let alive = true;
    const load: Promise<{ messages: Message[]; hasPrev: boolean; hasNext: boolean }> = cursor.kind === 'target'
      ? Promise.all([
          api.listMessages(target.chatId, cursor.seq, 10),
          api.listMessagesFrom(target.chatId, cursor.seq, 20),
        ]).then(([before, from]) => {
          const messages = [...before, ...from];
          const lastSeq = messages.at(-1)?.seq;
          return {
            messages,
            hasPrev: before.length === 10 && (before[0]?.seq ?? 0) > 0,
            hasNext: lastSeq != null && lastSeq < latestSeq,
          };
        })
      : cursor.kind === 'before'
        ? api.listMessages(target.chatId, cursor.seq, PAGE_SIZE).then((messages) => {
            const lastSeq = messages.at(-1)?.seq;
            return {
              messages,
              hasPrev: messages.length === PAGE_SIZE && (messages[0]?.seq ?? 0) > 0,
              hasNext: lastSeq != null && lastSeq < latestSeq,
            };
          })
        : api.listMessagesFrom(target.chatId, cursor.seq, PAGE_SIZE).then((messages) => {
            const lastSeq = messages.at(-1)?.seq;
            return {
              messages,
              hasPrev: (messages[0]?.seq ?? 0) > 0,
              hasNext: lastSeq != null && lastSeq < latestSeq,
            };
          });
    void load.then(({ messages, hasPrev, hasNext }) => {
      if (!alive) return;
      const prevPage = pageRef.current;
      if (messages.length === 0 && cursor.kind !== 'target' && prevPage && !prevPage.error && prevPage.messages.length > 0) {
        setPage({
          ...prevPage,
          cursor,
          hasPrev: cursor.kind === 'before' ? false : prevPage.hasPrev,
          hasNext: cursor.kind === 'from' ? false : prevPage.hasNext,
        });
        return;
      }
      setRendered({});
      const missing = cursor.kind === 'target' && !messages.some((message) => message.id === target.id);
      setPage({ cursor, messages, error: missing || messages.length === 0, hasPrev, hasNext });
      if (!missing && messages.length) {
        void api.renderFloors(target.chatId, messages.map(({ id }) => id))
          .then((result) => { if (alive) setRendered(result ?? {}); })
          .catch(() => undefined);
      }
    }).catch(() => {
      if (alive) {
        setRendered({});
        setPage({ cursor, messages: [], error: true, hasPrev: false, hasNext: false });
      }
    });
    return () => { alive = false; };
  }, [target.chatId, target.id, cursor, latestSeq]);
  useLayoutEffect(() => {
    if (!current || current.error) return;
    const el = list.current;
    if (!el) return;
    const floor = cursor.kind === 'target' ? el.querySelector<HTMLElement>('[data-history-target]') : null;
    if (!floor) { el.scrollTop = 0; return; }
    el.scrollTop += floor.getBoundingClientRect().top - el.getBoundingClientRect().top - 16;
  }, [cursor, current]);

  const first = current?.messages[0]?.seq;
  const last = current?.messages.at(-1)?.seq;
  return <section className="history-reader" role="region" aria-label="历史楼层">
    <header className="history-reader-bar">
      <strong>{current && !current.error ? `历史楼层 #${first}–#${last}` : `历史楼层 #${target.seq}`}</strong>
      <button type="button" ref={close} className="secondary" onClick={onClose}>回到最新</button>
      <button type="button" className="icon-button" aria-label="上一页楼层" disabled={!current || current.error || !current.hasPrev || first == null} onClick={() => setCursor({ kind: 'before', seq: first! })}><ChevronLeft size={16} /></button>
      <button type="button" className="icon-button" aria-label="下一页楼层" disabled={!current || current.error || !current.hasNext || last == null || last >= latestSeq} onClick={() => setCursor({ kind: 'from', seq: last! + 1 })}><ChevronRight size={16} /></button>
    </header>
    <div ref={list} className="history-reader-messages" aria-busy={!current}>
      {!current ? <p className="history-reader-status" role="status"><LoaderCircle size={15} className="spin" />正在读取楼层…</p>
        : current.error ? <div className="history-reader-status" role="status">无法读取这一页楼层。 <button type="button" onClick={() => setCursor({ ...cursor })}>重试</button></div>
          : current.messages.map((message) => <article className={`message ${message.role}`} key={message.id} data-history-target={message.id === target.id ? '' : undefined}>
            <div className="message-meta"><span className={`role-dot ${message.role}`} /><strong>{message.role === 'user' ? '你' : message.role === 'opening' ? '开场' : card.name}</strong><span>#{message.seq}</span></div>
            <MessageContent card={card} message={message} content={message.content} maxSeq={latestSeq}
              rendered={rendered[String(message.id)]} displayRegexScripts={displayRegexScripts}
              chatId={target.chatId} messageIndex={message.seq} illustrations={illustrationsByMsg.get(message.id)} readOnly />
          </article>)}
    </div>
  </section>;
}
