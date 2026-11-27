import { useMemo, useState } from 'react';
import {
  BookOpen, Import, Info, KeyRound, Layers, Menu, MessageSquare, Pencil, Search, Settings2, Terminal, Trash2, Wand2, X,
} from './icons';
import { useBackHandler } from '../lib/backStack';
import { APP_VERSION } from '../lib/version';
import type { CardSummary, ChatSummary } from '../types';

type HomeTab = 'chats' | 'cards' | 'bench';
export type MobileSettingsTab = 'models' | 'logs' | 'about' | null;

interface Props {
  cards: CardSummary[];
  covers: Record<string, string>;
  recentChats: ChatSummary[];
  selectedCardId: string | null;
  onOpenCard: (card: CardSummary) => void;
  onSelectChat: (chat: ChatSummary) => void;
  onNewChat: (card: CardSummary) => void;
  onOpenWorkbench: (card: CardSummary) => void;
  onImport: () => void;
  onEditCard: (card: CardSummary) => void;
  onDeleteCard: (card: CardSummary) => void;
  onOpenWorldbooks: () => void;
  onOpenSettings: (initialTab?: MobileSettingsTab) => void;
}

/** 移动端主界面：左上角侧拉抽屉（总设置与快捷入口）+ 顶栏 + 四分页底栏（对话 / 角色卡 / 工作台 / 世界书）。 */
export function MobileLibrary(props: Props) {
  const [homeTab, setHomeTab] = useState<HomeTab>('cards');
  const [query, setQuery] = useState('');
  const [drawerOpen, setDrawerOpen] = useState(false);

  // Android 返回键：先关左侧抽屉，再从非首页 tab 退回角色卡首页
  useBackHandler(homeTab !== 'cards', () => setHomeTab('cards'));
  useBackHandler(drawerOpen, () => setDrawerOpen(false));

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
      : '角色卡';
  const recentChats = props.recentChats ?? [];
  const countBadge = homeTab === 'chats'
    ? (recentChats.length ? `${recentChats.length}` : '')
    : (props.cards.length ? `${props.cards.length}` : '');

  const openFromDrawer = (action: () => void) => {
    setDrawerOpen(false);
    action();
  };

  return (
    <div className="mobile-library">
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
            <strong style={{ fontSize: 19, letterSpacing: '-0.01em' }}>{title}</strong>
            {countBadge && <small className="muted" style={{ fontFamily: 'var(--font-mono)', fontSize: 12 }}>{countBadge}</small>}
          </span>
        </div>
        <div className="mobile-appbar-actions">
          <button type="button" className="icon-button" aria-label="导入角色卡" onClick={props.onImport}>
            <Import size={19} />
          </button>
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
                  <button type="button" className="secondary" onClick={() => props.onOpenSettings('models')}>
                    <Settings2 size={16} />配置模型与服务
                  </button>
                </div>
              </div>
            ) : (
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
            )}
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
              {props.cards.map((item) => (
                <button key={item.id} type="button" className="mobile-chat-row" onClick={() => props.onOpenWorkbench(item)}>
                  <span className="mobile-chat-row-main">
                    <strong>{item.name}</strong>
                    {item.creator && <small>{item.creator}</small>}
                  </span>
                  <span className="pill">工作台</span>
                </button>
              ))}
            </div>
          )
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
        <button type="button" onClick={props.onOpenWorldbooks}>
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
              <button type="button" className="mobile-drawer-item" onClick={() => openFromDrawer(() => props.onOpenSettings('models'))}>
                <KeyRound size={18} />
                <span>模型与 API Key</span>
              </button>
              <button type="button" className="mobile-drawer-item" onClick={() => openFromDrawer(props.onOpenWorldbooks)}>
                <BookOpen size={18} />
                <span>世界书库</span>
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
            <footer className="mobile-drawer-footer">
              <span className="status-dot" />
              <span>{/Android/i.test(navigator.userAgent) ? 'Android' : 'Mobile'} · Rust Core</span>
            </footer>
          </aside>
        </div>
      )}
    </div>
  );
}
