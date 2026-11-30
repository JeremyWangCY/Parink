import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Search, X } from '../icons';
import { snippetAround } from '../../lib/search';
import { uia, UIA_IDS } from '../../lib/uia';
import type { Message } from '../../types';

function Highlighted({ text, query }: { text: string; query: string }) {
  const q = query.trim();
  const slice = snippetAround(text, q, 140);
  if (!q) return <>{slice}</>;
  const lower = slice.toLowerCase();
  const needle = q.toLowerCase();
  const parts: ReactNode[] = [];
  let cursor = 0;
  let key = 0;
  while (cursor < slice.length) {
    const hit = lower.indexOf(needle, cursor);
    if (hit < 0) {
      parts.push(slice.slice(cursor));
      break;
    }
    if (hit > cursor) parts.push(slice.slice(cursor, hit));
    parts.push(<mark key={key++}>{slice.slice(hit, hit + q.length)}</mark>);
    cursor = hit + q.length;
  }
  return <>{parts}</>;
}

export function FloorSearch({
  onSearch,
  onJump,
  onClose,
}: {
  onSearch: (query: string) => Promise<Message[]>;
  onJump: (message: Message) => Promise<void>;
  onClose: () => void;
}) {
  const [query, setQuery] = useState('');
  const [result, setResult] = useState<{ query: string; phase: 'loading' | 'done' | 'error'; matches: Message[] } | null>(null);
  const request = useRef(0);
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;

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

  const run = async () => {
    const term = query.trim();
    if (!term) return;
    const token = ++request.current;
    setResult({ query: term, phase: 'loading', matches: [] });
    try {
      const matches = await onSearch(term);
      if (request.current === token) setResult({ query: term, phase: 'done', matches });
    } catch {
      if (request.current === token) setResult({ query: term, phase: 'error', matches: [] });
    }
  };

  return (
    <form
      className="floor-search"
      {...uia(UIA_IDS.chat.search, '楼层搜索')}
      onSubmit={(event) => {
        event.preventDefault();
        void run();
      }}
    >
      <Search size={16} />
      <input
        autoFocus
        aria-label="搜索正文"
        value={query}
        onChange={(event) => {
          ++request.current;
          setResult(null);
          setQuery(event.target.value);
        }}
        placeholder="搜索完整对话正文"
      />
      <button type="submit" className="secondary" disabled={!query.trim() || result?.phase === 'loading'}>
        搜索
      </button>
      <button type="button" className="icon-button" onClick={onClose} aria-label="关闭搜索">
        <X size={16} />
      </button>
      {result && (
        <div className="search-results" aria-busy={result.phase === 'loading'}>
          <p className="search-summary" role="status">
            {result.phase === 'loading'
              ? '正在搜索…'
              : result.phase === 'error'
                ? '搜索失败，请重试。'
                : result.matches.length
                  ? (result.matches.length === 100 ? '显示前 100 个结果' : `${result.matches.length} 个结果`)
                  : '没有找到匹配的正文。'}
          </p>
          {result.matches.map((message) => (
            <button type="button" key={message.id} onClick={() => void onJump(message)}>
              <span>
                #{message.seq} · {message.role === 'user' ? '玩家' : message.role === 'opening' ? '开场' : message.role === 'assistant' ? '角色' : message.role}
              </span>
              <p>
                <Highlighted text={message.content} query={result.query} />
              </p>
            </button>
          ))}
        </div>
      )}
    </form>
  );
}
