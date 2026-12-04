import { useCallback, useEffect, useMemo, useRef, useState, type ChangeEvent } from 'react';
import {
  BookOpen, ChevronRight, Import, Info, Layers, Menu, MessageSquare, Pencil, Plus, Search, Settings2, Terminal, Trash2, Upload, Wand2, X,
} from './icons';
import { useConfirm } from './ConfirmDialog';
import { api } from '../lib/api';
import { useBackHandler, useEscapeKey } from '../lib/backStack';
import { APP_VERSION } from '../lib/version';
import { isSubmitEnter } from '../lib/ime';
import { parseImportedWorldbookJson } from '../lib/worldbook';
import type { CardSummary, ChatSummary, WorldbookSummary } from '../types';

type HomeTab = 'chats' | 'cards' | 'bench' | 'books';
export type MobileSettingsTab = 'models' | 'logs' | 'about' | null;

interface Props {
  cards: CardSummary[];
  covers: Record<string, string>;
  recentChats: ChatSummary[];
  selectedCardId: string | null;
  worldbooksRevision?: number;
  onOpenCard: (card: CardSummary) => void;
  onSelectChat: (chat: ChatSummary) => void;
  onNewChat: (card: CardSummary) => void;
  onOpenWorkbench: (card: CardSummary) => void;
  onImport: () => void;
  onEditCard: (card: CardSummary) => void;
  onDeleteCard: (card: CardSummary) => void;
  onOpenWorldbook: (bookName: string | null) => void;
  onOpenSettings: (initialTab?: MobileSettingsTab) => void;
  notify?: (message: string) => void;
}

/** 移动端主界面：左上角侧拉抽屉（全局设置与次级入口）+ 顶栏 + 四分页底栏（对话 / 角色卡 / 工作台 / 世界书，全部内联常驻底栏）。 */
export function MobileLibrary(props: Props) {
  const confirm = useConfirm();
  const [homeTab, setHomeTab] = useState<HomeTab>('cards');
  const [query, setQuery] = useState('');
  const [drawerOpen, setDrawerOpen] = useState(false);

  // 内联「世界书」一级页状态
  const [books, setBooks] = useState<WorldbookSummary[]>([]);
  const [newBookName, setNewBookName] = useState('');
  const [bookCreateOpen, setBookCreateOpen] = useState(false);
  const [booksBusy, setBooksBusy] = useState(false);
  const [booksError, setBooksError] = useState('');
  const bookFileInputRef = useRef<HTMLInputElement | null>(null);

  const refreshBooks = useCallback(async () => {
    try {
      setBooks(await api.listWorldbooks());
      setBooksError('');
    } catch (reason) {
      setBooksError(`读取世界书失败：${String(reason)}`);
    }
  }, []);

  useEffect(() => {
    if (homeTab === 'books') {
      void refreshBooks();
    }
  }, [homeTab, props.worldbooksRevision, refreshBooks]);

  // Android 返回键：先关左侧抽屉，再从非首页 tab 退回角色卡首页
  useBackHandler(homeTab !== 'cards', () => setHomeTab('cards'));
  useBackHandler(drawerOpen, () => setDrawerOpen(false));
  // Esc 与系统返回键成对挂：只挂 useBackHandler 时，浏览器/桌面端按 Esc 关不掉抽屉（守关 0.4 走查）。
  useEscapeKey(drawerOpen, () => setDrawerOpen(false));

  const cardById = useMemo(
    () => new Map(props.cards.map((item) => [item.id, item])),
    [props.cards],
  );

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return props.cards;
    return props.cards.filter((item) => (
      item.name.toLowerCase().includes(q)
      || item.creator.toLowerCase().includes(q)
      || item.tags.some((tag) => tag.toLowerCase().includes(q))
    ));
  }, [props.cards, query]);

  const title = homeTab === 'chats'
    ? '对话'
    : homeTab === 'bench'
      ? '工作台'
      : homeTab === 'books'
        ? '世界书'
        : '角色卡';
  const recentChats = props.recentChats ?? [];
  const countBadge = homeTab === 'chats'
    ? (recentChats.length ? `${recentChats.length}` : '')
    : homeTab === 'books'
      ? (books.length ? `${books.length}` : '')
      : (props.cards.length ? `${props.cards.length}` : '');

  const openFromDrawer = (action: () => void) => {
    setDrawerOpen(false);
    action();
  };

  const createBook = async () => {
    const name = newBookName.trim();
    if (!name) {
      setBooksError('世界书名字不能为空');
      return;
    }
    setBooksBusy(true);
    setBooksError('');
    try {
      if (books.some((item) => item.name === name)) {
        setNewBookName('');
        props.notify?.(`世界书「${name}」已存在，已打开`);
        props.onOpenWorldbook(name);
        return;
      }
      await api.writeWorldbook(name, []);
      setNewBookName('');
      await refreshBooks();
      props.notify?.(`已创建世界书「${name}」`);
      props.onOpenWorldbook(name);
    } catch (reason) {
      setBooksError(`创建世界书失败：${String(reason)}`);
    } finally {
      setBooksBusy(false);
    }
  };

  const importBookJson = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) return;
    setBooksBusy(true);
    setBooksError('');
    try {
      const text = await file.text();
      const parsed = parseImportedWorldbookJson(text, file.name);
      await api.writeWorldbook(parsed.name, parsed.entries);
      await refreshBooks();
      props.notify?.(`已导入世界书「${parsed.name}」（${parsed.entries.length} 条）`);
      props.onOpenWorldbook(parsed.name);
    } catch (reason) {
      setBooksError(`导入世界书 JSON 失败：${String(reason)}`);
    } finally {
      setBooksBusy(false);
    }
  };

  const deleteBook = async (name: string) => {
    const confirmed = await confirm({
      title: '删除世界书',
      message: `删除世界书「${name}」及其全部条目？角色卡上的关联绑定将变为无效引用。`,
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    setBooksBusy(true);
    setBooksError('');
    try {
      await api.deleteWorldbook(name);
      await refreshBooks();
      props.notify?.(`已删除世界书「${name}」`);
    } catch (reason) {
      setBooksError(`删除世界书失败：${String(reason)}`);
    } finally {
      setBooksBusy(false);
    }
  };

  return (
    <div
      className="mobile-library"
      onTouchStart={(ev) => {
        const t = ev.touches[0];
        if (t && t.clientX <= 24) {
          (ev.currentTarget as HTMLElement & { __leftEdge?: { x: number; y: number } }).__leftEdge = { x: t.clientX, y: t.clientY };
        }
      }}
      onTouchEnd={(ev) => {
        const el = ev.currentTarget as HTMLElement & { __leftEdge?: { x: number; y: number } };
        const s = el.__leftEdge;
        el.__leftEdge = undefined;
        const t = ev.changedTouches[0];
        if (s && t && t.clientX - s.x >= 56 && Math.abs(t.clientY - s.y) < 40) {
          setDrawerOpen(true);
        }
      }}
    >
      <input
        ref={bookFileInputRef}
        type="file"
        accept=".json,application/json"
        style={{ display: 'none' }}
        onChange={(event) => void importBookJson(event)}
      />
      <header className="mobile-appbar">
        <div className="mobile-appbar-left">
          <button
            type="button"
            className="icon-button"
            aria-label="打开菜单与设置"
            aria-expanded={drawerOpen}
            onClick={() => setDrawerOpen(true)}
          >
            <Menu size={20} />
          </button>
          <span className="mobile-brand">
            <strong style={{ fontSize: 'var(--fs-display)', letterSpacing: '-0.01em' }}>{title}</strong>
            {countBadge && <small className="mobile-brand-count">{countBadge}</small>}
          </span>
        </div>
        <div className="mobile-appbar-actions">
          {homeTab === 'cards' && (
            <button type="button" className="icon-button" aria-label="导入角色卡" onClick={props.onImport}>
              <Import size={19} />
            </button>
          )}
          {homeTab === 'books' && (
            <button
              type="button"
              className="icon-button"
              aria-label="导入世界书 JSON"
              disabled={booksBusy}
              onClick={() => bookFileInputRef.current?.click()}
            >
              <Upload size={19} />
            </button>
          )}
          {homeTab === 'chats' && (
            <button
              type="button"
              className="icon-button"
              aria-label="新建对话"
              title="新建对话"
              onClick={() => {
                const target = props.selectedCardId ? cardById.get(props.selectedCardId) : props.cards[0];
                if (target) props.onNewChat(target);
                else setHomeTab('cards');
              }}
            >
              <Plus size={19} />
            </button>
          )}
        </div>
      </header>

      <div className="mobile-library-body">
        {homeTab === 'chats' && (
          recentChats.length === 0 ? (
            <div className="mobile-empty-home">
              <MessageSquare size={34} />
              <strong>暂无对话</strong>
              <div className="mobile-empty-actions">
                <button type="button" className="primary" onClick={() => setHomeTab('cards')}>
                  <Layers size={16} />去角色卡开局
                </button>
              </div>
            </div>
          ) : (
            <div className="mobile-chat-list">
              {recentChats.map((item) => {
                const owner = cardById.get(item.cardId);
                return (
                  <button key={item.id} type="button" className="mobile-chat-row" onClick={() => props.onSelectChat(item)}>
                    <span className="mobile-chat-row-main">
                      <strong>{item.title}</strong>
                      {owner && <small>{owner.name}</small>}
                    </span>
                    <small>{new Date(item.updatedAt).toLocaleDateString()}</small>
                  </button>
                );
              })}
            </div>
          )
        )}

        {homeTab === 'cards' && (
          <>
            {recentChats.length > 0 && (() => {
              const latest = recentChats[0];
              const owner = cardById.get(latest.cardId);
              return (
                <button
                  type="button"
                  className="mobile-resume-bar"
                  onClick={() => props.onSelectChat(latest)}
                >
                  <span className="mobile-resume-copy">
                    <small className="muted">继续上次</small>
                    <strong>{owner ? `${owner.name} · ${latest.title}` : latest.title}</strong>
                  </span>
                  <ChevronRight size={16} className="muted" />
                </button>
              );
            })()}
            {props.cards.length > 0 && (
              <div className="mobile-search-box">
                <Search size={15} />
                <input
                  value={query}
                  onChange={(event) => setQuery(event.target.value)}
                  placeholder="搜索角色卡或标签"
                />
                {query && <button type="button" className="icon-button" aria-label="清空搜索" onClick={() => setQuery('')}><X size={15} /></button>}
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
                  <button type="button" className="secondary" onClick={() => props.onOpenSettings('models')}>
                    <Settings2 size={16} />配置模型与服务
                  </button>
                </div>
              </div>
            ) : filtered.length ? (
              <div className="mobile-card-grid">
                {filtered.map((item) => {
                  const cover = props.covers[item.id];
                  const initial = (item.name.trim()[0] ?? 'P').toUpperCase();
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
            ) : <div className="mobile-empty-home mobile-search-empty"><Search size={30} /><strong>没有匹配的角色卡</strong><button type="button" className="secondary" onClick={() => setQuery('')}>清空搜索</button></div>}
          </>
        )}

        {homeTab === 'bench' && (
          props.cards.length === 0 ? (
            <div className="mobile-empty-home">
              <Wand2 size={34} />
              <strong>暂无可改造角色卡</strong>
              <div className="mobile-empty-actions">
                <button type="button" className="primary" onClick={props.onImport}>
                  <Import size={16} />导入角色卡
                </button>
              </div>
            </div>
          ) : (
            <div className="mobile-chat-list">
                {props.cards.map((item) => <button key={item.id} type="button" className="mobile-chat-row" onClick={() => props.onOpenWorkbench(item)}><span className="mobile-chat-row-main"><strong>{item.name}</strong>{item.tags.length > 0 && <small>{item.tags.slice(0, 2).join(' / ')}</small>}</span><ChevronRight size={16} className="muted" /></button>)}
            </div>
          )
        )}

        {homeTab === 'books' && (
          <>
            {bookCreateOpen ? <div className="mobile-book-create">
              <input
                value={newBookName}
                onChange={(event) => setNewBookName(event.target.value)}
                onKeyDown={(event) => { if (isSubmitEnter(event)) void createBook(); }}
                placeholder="世界书名称"
                aria-label="世界书名称"
              />
              <button type="button" className="primary" disabled={booksBusy} onClick={() => void createBook()}>
                <Plus size={15} />创建
              </button>
              <button type="button" className="icon-button" aria-label="取消新建" onClick={() => { setBookCreateOpen(false); setNewBookName(''); }}><X size={16} /></button>
            </div> : <div className="mobile-book-toolbar"><button type="button" className="secondary" disabled={booksBusy} onClick={() => setBookCreateOpen(true)}><Plus size={15} />新建世界书</button></div>}
            {booksError && (
              <p className="error-banner" style={{ margin: 0 }}>
                {booksError}
                <button type="button" onClick={() => setBooksError('')}>×</button>
              </p>
            )}
            {books.length === 0 ? (
              <div className="mobile-empty-home">
                <BookOpen size={36} />
                <strong>暂无世界书</strong>
                <div className="mobile-empty-actions">
                  <button type="button" className="primary" disabled={booksBusy} onClick={() => bookFileInputRef.current?.click()}>
                    <Upload size={16} />导入世界书 JSON
                  </button>
                </div>
              </div>
            ) : (
              <div className="mobile-chat-list">
                {books.map((book) => (
                  <div key={book.name} className="mobile-book-row">
                    <button
                      type="button"
                      className="mobile-book-row-main"
                      onClick={() => props.onOpenWorldbook(book.name)}
                    >
                      <span className="mobile-chat-row-main">
                        <strong>{book.name}</strong>
                        <small className="mono">{book.entries} 条</small>
                      </span>
                      <ChevronRight size={16} className="muted" />
                    </button>
                    <button
                      type="button"
                      className="icon-button mobile-book-delete"
                      aria-label={`删除世界书 ${book.name}`}
                      disabled={booksBusy}
                      onClick={() => void deleteBook(book.name)}
                    >
                      <Trash2 size={15} />
                    </button>
                  </div>
                ))}
              </div>
            )}
          </>
        )}
      </div>

      <nav className="mobile-bottom-nav" aria-label="主导航">
        <button type="button" className={homeTab === 'chats' ? 'active' : ''} onClick={() => setHomeTab('chats')}>
          <span className="mobile-nav-pill"><MessageSquare size={19} /></span>
          <span>对话</span>
        </button>
        <button type="button" className={homeTab === 'cards' ? 'active' : ''} onClick={() => setHomeTab('cards')}>
          <span className="mobile-nav-pill"><Layers size={19} /></span>
          <span>角色卡</span>
        </button>
        <button type="button" className={homeTab === 'bench' ? 'active' : ''} onClick={() => setHomeTab('bench')}>
          <span className="mobile-nav-pill"><Wand2 size={19} /></span>
          <span>工作台</span>
        </button>
        <button type="button" className={homeTab === 'books' ? 'active' : ''} onClick={() => setHomeTab('books')}>
          <span className="mobile-nav-pill"><BookOpen size={19} /></span>
          <span>世界书</span>
        </button>
      </nav>

      {drawerOpen && (
        <div className="mobile-drawer-backdrop" onClick={() => setDrawerOpen(false)}>
          <aside className="mobile-drawer" role="dialog" aria-modal="true" aria-label="主菜单" onClick={(e) => e.stopPropagation()}>
            <header className="mobile-drawer-head">
              <div className="mobile-drawer-brand">
                <span className="brand-mark">P</span>
                <div>
                  <strong>Parink</strong>
                  <small className="mono">v{APP_VERSION}</small>
                </div>
              </div>
              <button type="button" className="icon-button" aria-label="关闭菜单" onClick={() => setDrawerOpen(false)}>
                <X size={18} />
              </button>
            </header>
            <nav className="mobile-drawer-nav">
              <button type="button" className="mobile-drawer-item" onClick={() => openFromDrawer(() => props.onOpenSettings(null))}>
                <Settings2 size={18} />
                <span>设置中心</span>
              </button>
              <button type="button" className="mobile-drawer-item" onClick={() => openFromDrawer(props.onImport)}>
                <Import size={18} />
                <span>导入角色卡</span>
              </button>
              <hr className="mobile-drawer-sep" />
              <button type="button" className="mobile-drawer-item" onClick={() => openFromDrawer(() => props.onOpenSettings('logs'))}>
                <Terminal size={18} />
                <span>运行日志</span>
              </button>
              <button type="button" className="mobile-drawer-item" onClick={() => openFromDrawer(() => props.onOpenSettings('about'))}>
                <Info size={18} />
                <span>关于与更新</span>
              </button>
            </nav>
          </aside>
        </div>
      )}
    </div>
  );
}
