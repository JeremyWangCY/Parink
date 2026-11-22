import { useMemo, useState } from 'react';
import { BookOpen, Import, Pencil, Plus, Search, Settings2, Trash2 } from './icons';
import type { CardSummary, ChatSummary } from '../types';

interface Props {
  cards: CardSummary[];
  covers: Record<string, string>;
  chats: ChatSummary[];
  selectedCardId: string | null;
  onOpenCard: (card: CardSummary) => void;
  onSelectChat: (chat: ChatSummary) => void;
  onNewChat: (card: CardSummary) => void;
  onImport: () => void;
  onEditCard: (card: CardSummary) => void;
  onDeleteCard: (card: CardSummary) => void;
  onOpenWorldbooks: () => void;
  onOpenSettings: () => void;
}

/** 移动端角色卡库首页（对齐 Kotlin `CardLibraryScreen`）：全屏卡片网格 + 顶栏直达设置/世界书/导入。 */
export function MobileLibrary(props: Props) {
  const [query, setQuery] = useState('');
  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return props.cards;
    return props.cards.filter((item) => (
      item.name.toLowerCase().includes(q)
      || item.creator.toLowerCase().includes(q)
      || item.tags.some((tag) => tag.toLowerCase().includes(q))
    ));
  }, [props.cards, query]);

  return (
    <div className="mobile-library">
      <header className="mobile-appbar">
        <span className="mobile-brand">
          <span className="brand-mark">G</span>
          <strong>GoRP</strong>
        </span>
        <div className="mobile-appbar-actions">
          <button type="button" className="icon-button" aria-label="世界书库" onClick={props.onOpenWorldbooks}>
            <BookOpen size={19} />
          </button>
          <button type="button" className="icon-button" aria-label="导入角色卡" onClick={props.onImport}>
            <Import size={19} />
          </button>
          <button type="button" className="icon-button" aria-label="设置" onClick={props.onOpenSettings}>
            <Settings2 size={19} />
          </button>
        </div>
      </header>

      <div className="mobile-library-body">
        {props.cards.length > 0 && (
          <div className="mobile-search-box">
            <Search size={15} />
            <input
              value={query}
              onChange={(event) => setQuery(event.target.value)}
              placeholder="搜索角色卡或标签"
            />
          </div>
        )}

        {props.cards.length === 0 ? (
          <div className="mobile-empty-home">
            <BookOpen size={36} />
            <strong>暂无角色卡</strong>
            <div className="mobile-empty-actions">
              <button type="button" className="primary" onClick={props.onImport}>
                <Import size={16} />导入角色卡
              </button>
              <button type="button" className="secondary" onClick={props.onOpenSettings}>
                <Settings2 size={16} />配置模型与服务
              </button>
            </div>
          </div>
        ) : (
          <div className="mobile-card-grid">
            {filtered.map((item) => {
              const cover = props.covers[item.id];
              const initial = (item.name.trim()[0] ?? 'G').toUpperCase();
              return (
                <article
                  key={item.id}
                  className={`mobile-card-tile${item.id === props.selectedCardId ? ' active' : ''}`}
                  onClick={() => props.onOpenCard(item)}
                >
                  <div className="mobile-card-cover">
                    {cover ? <img src={cover} alt={item.name} /> : <span>{initial}</span>}
                    <div className="mobile-card-tile-actions" onClick={(event) => event.stopPropagation()}>
                      <button type="button" className="icon-button" aria-label={`编辑 ${item.name}`} onClick={() => props.onEditCard(item)}>
                        <Pencil size={14} />
                      </button>
                      <button type="button" className="icon-button" aria-label={`删除 ${item.name}`} onClick={() => props.onDeleteCard(item)}>
                        <Trash2 size={14} />
                      </button>
                    </div>
                  </div>
                  <div className="mobile-card-meta">
                    <strong>{item.name}</strong>
                    {(item.creator || item.tags.length > 0) && (
                      <small>{[item.creator, item.tags.slice(0, 2).join(' / ')].filter(Boolean).join(' · ')}</small>
                    )}
                  </div>
                </article>
              );
            })}
          </div>
        )}

        {props.chats.length > 0 && (
          <section className="mobile-recent-chats">
            <header>
              <span>最近对话</span>
              {props.cards.find((c) => c.id === props.selectedCardId) && (
                <button
                  type="button"
                  className="text-button"
                  onClick={() => {
                    const current = props.cards.find((c) => c.id === props.selectedCardId);
                    if (current) props.onNewChat(current);
                  }}
                >
                  <Plus size={14} />新对话
                </button>
              )}
            </header>
            <div className="mobile-chat-list">
              {props.chats.slice(0, 6).map((item) => (
                <button key={item.id} type="button" className="mobile-chat-row" onClick={() => props.onSelectChat(item)}>
                  <strong>{item.title}</strong>
                  <small>{new Date(item.updatedAt).toLocaleDateString()}</small>
                </button>
              ))}
            </div>
          </section>
        )}
      </div>
    </div>
  );
}
