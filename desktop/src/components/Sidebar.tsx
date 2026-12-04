import { useEffect, useMemo, useRef, useState, type ChangeEvent, type ReactNode } from 'react';
import {
  BookOpen, Check, ChevronRight, Import, Layers, MessageSquare, Pencil, Plus, Search, Settings2, Trash2, Upload, Wand2, X,
} from './icons';
import { useConfirm } from './ConfirmDialog';
import { api } from '../lib/api';
import { clearChatDraft } from '../lib/chatDraft';
import { parseImportedWorldbookJson } from '../lib/worldbook';
import { isSubmitEnter } from '../lib/ime';
import type { CardSummary, ChatSummary, WorldbookSummary } from '../types';
import { uia, UIA_IDS } from '../lib/uia';

/** 桌面端四分区：与移动端底栏同义（对话 / 角色卡 / 工作台 / 世界书），只决定侧栏列表内容。 */
export type SidebarSection = 'chats' | 'cards' | 'bench' | 'books';

const SECTIONS: { id: SidebarSection; label: string; Icon: typeof MessageSquare }[] = [
  { id: 'chats', label: '对话', Icon: MessageSquare },
  { id: 'cards', label: '角色卡', Icon: Layers },
  { id: 'bench', label: '工作台', Icon: Wand2 },
  { id: 'books', label: '世界书', Icon: BookOpen },
];

interface Props {
  /** 受控分区：主区要跟着分区换，状态提到 App 里。 */
  section?: SidebarSection;
  onSectionChange?: (next: SidebarSection) => void;
  cards: CardSummary[];
  covers: Record<string, string>;
  chats: ChatSummary[];
  selectedCardId: string | null;
  currentChatId: string | null;
  onSelectCard: (card: CardSummary) => void;
  onSelectChat: (chat: ChatSummary) => void;
  onImport: () => Promise<void>;
  onImportChat?: () => Promise<void>;
  onNewChat: () => void;
  onDeleteCard: (card: CardSummary) => void;
  onEditCard: (card: CardSummary) => void;
  onOpenSettings: () => void;
  /** 打开某张卡的工作台（无需先选中该卡）。 */
  onOpenWorkbench: (card: CardSummary) => void;
  /** 打开世界书；传名字直接进该本，传 null 进世界书库总览。 */
  onOpenWorldbook: (bookName: string | null) => void;
  worldbooksRevision?: number;
  /** 对话列表被本组件改动后通知上层刷新（可选；未传入时本组件只更新本地列表）。 */
  onChatsChanged?: () => void;
  /** 当前选中对话被删除时通知上层清空对话视图。 */
  onCurrentChatDeleted?: () => void;
  notify?: (message: string) => void;
}

export function Sidebar(props: Props) {
  const confirm = useConfirm();
  // 与移动端底栏一致：开机落在「角色卡」库，对话列表在「对话」分区。
  const [localSection, setLocalSection] = useState<SidebarSection>('cards');
  const section = props.section ?? localSection;
  const [query, setQuery] = useState('');
  const [localChats, setLocalChats] = useState<ChatSummary[]>(props.chats);
  const [recent, setRecent] = useState<ChatSummary[]>([]);
  const [renamingId, setRenamingId] = useState<string | null>(null);
  const [renameDraft, setRenameDraft] = useState('');
  const [rowError, setRowError] = useState('');
  const [books, setBooks] = useState<WorldbookSummary[]>([]);
  const [newBookName, setNewBookName] = useState('');
  const [bookCreateOpen, setBookCreateOpen] = useState(false);
  const [booksBusy, setBooksBusy] = useState(false);
  const bookFileRef = useRef<HTMLInputElement | null>(null);

  useEffect(() => { setLocalChats(props.chats); }, [props.chats]);

  const cardById = useMemo(() => new Map(props.cards.map((item) => [item.id, item])), [props.cards]);

  // 角色卡被外部删除时立即剔除其残留最近对话，避免在「对话」分区或继续上次入口出现幽灵行。
  useEffect(() => {
    setRecent((current) => {
      const next = current.filter((chat) => cardById.has(chat.cardId));
      return next.length === current.length ? current : next;
    });
  }, [cardById]);

  // 跨卡最近对话：进入「对话」分区时拉取；本组件改动、角色卡增删、外部新建/分支/切换对话后自动失效重拉。
  const [recentNonce, setRecentNonce] = useState(0);
  const [loadedRecentKey, setLoadedRecentKey] = useState<string | null>(null);
  const externalChatsSignature = useMemo(() => {
    const cardIds = props.cards.map((c) => c.id).join(',');
    const chatSig = props.chats.map((c) => `${c.id}:${c.updatedAt}:${c.title}`).join(',');
    return `${cardIds}|${chatSig}|${props.currentChatId ?? ''}`;
  }, [props.cards, props.chats, props.currentChatId]);
  const currentRecentKey = `${recentNonce}|${externalChatsSignature}`;
  const recentStale = section === 'chats' && loadedRecentKey !== currentRecentKey;
  useEffect(() => {
    if (!recentStale || typeof api.recentChats !== 'function') return;
    let alive = true;
    void (async () => {
      try {
        const next = await api.recentChats();
        if (!alive) return;
        setRecent(next);
        setLoadedRecentKey(currentRecentKey);
      } catch (reason) {
        if (alive) setRowError(`读取对话失败：${String(reason)}`);
      }
    })();
    return () => { alive = false; };
  }, [recentStale, currentRecentKey]);

  // 世界书列表：进入分区时拉一次；本分区改动或上层刷新出新的 revision 后重拉（loadedBooksRevision 充当缓存键）。
  const [loadedBooksRevision, setLoadedBooksRevision] = useState(-1);
  const booksRevision = props.worldbooksRevision ?? 0;
  const booksStale = section === 'books' && loadedBooksRevision !== booksRevision;
  useEffect(() => {
    if (!booksStale || typeof api.listWorldbooks !== 'function') return;
    let alive = true;
    void (async () => {
      try {
        const next = await api.listWorldbooks();
        if (!alive) return;
        setBooks(next);
        setLoadedBooksRevision(booksRevision);
      } catch (reason) {
        if (alive) setRowError(`读取世界书失败：${String(reason)}`);
      }
    })();
    return () => { alive = false; };
  }, [booksStale, booksRevision]);
  const invalidateBooks = () => setLoadedBooksRevision(-1);

  const q = query.trim().toLowerCase();

  const cards = useMemo(
    () => props.cards.filter((card) => `${card.name} ${card.creator} ${card.tags.join(' ')}`.toLowerCase().includes(q)),
    [props.cards, q],
  );

  // 对话分区：本卡对话 + 跨卡最近对话，按更新时间倒序（对齐移动端 recentChats 列表）。
  const chats = useMemo(() => {
    const merged = new Map<string, ChatSummary>();
    for (const chat of [...recent, ...localChats]) merged.set(chat.id, chat);
    return [...merged.values()]
      .filter((chat) => `${chat.title} ${cardById.get(chat.cardId)?.name ?? ''}`.toLowerCase().includes(q))
      .sort((a, b) => b.updatedAt - a.updatedAt);
  }, [recent, localChats, cardById, q]);

  const resumeChat = recent.length ? [...recent].sort((a, b) => b.updatedAt - a.updatedAt)[0] : localChats[0] ?? null;

  const switchSection = (next: SidebarSection) => {
    setLocalSection(next);
    props.onSectionChange?.(next);
    setQuery('');
    setRowError('');
    setRenamingId(null);
  };

  const refreshChats = async () => {
    if (props.selectedCardId) {
      try {
        setLocalChats(await api.listChats(props.selectedCardId));
      } catch (reason) {
        setRowError(String(reason));
      }
    }
    setRecentNonce((value) => value + 1);
    props.onChatsChanged?.();
  };

  const startRename = (chat: ChatSummary) => {
    setRenamingId(chat.id);
    setRenameDraft(chat.title);
    setRowError('');
  };
  const cancelRename = () => { setRenamingId(null); setRenameDraft(''); };
  const commitRename = async (chat: ChatSummary) => {
    const title = renameDraft.trim();
    if (!title) { setRowError('对话标题不能为空'); return; }
    if (title === chat.title) { cancelRename(); return; }
    try {
      await api.renameChat(chat.id, title);
      cancelRename();
      await refreshChats();
      props.notify?.('对话已重命名');
    } catch (reason) {
      setRowError(`重命名失败：${String(reason)}`);
    }
  };
  const removeChat = async (chat: ChatSummary) => {
    const confirmed = await confirm({
      title: '删除对话',
      message: `删除对话「${chat.title}」及其全部消息？此操作不可撤销。`,
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    try {
      await api.deleteChat(chat.id);
      clearChatDraft(chat.id);
      if (chat.id === props.currentChatId) props.onCurrentChatDeleted?.();
      await refreshChats();
      props.notify?.('对话已删除');
    } catch (reason) {
      setRowError(`删除失败：${String(reason)}`);
    }
  };

  const createBook = async () => {
    const name = newBookName.trim();
    if (!name) { setRowError('世界书名字不能为空'); return; }
    setBooksBusy(true);
    setRowError('');
    try {
      if (books.some((item) => item.name === name)) {
        setNewBookName('');
        props.notify?.(`世界书「${name}」已存在，已打开`);
        props.onOpenWorldbook(name);
        return;
      }
      await api.writeWorldbook(name, []);
      setNewBookName('');
      invalidateBooks();
      props.notify?.(`已创建世界书「${name}」`);
      props.onOpenWorldbook(name);
    } catch (reason) {
      setRowError(`创建世界书失败：${String(reason)}`);
    } finally {
      setBooksBusy(false);
    }
  };

  const importBookJson = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) return;
    setBooksBusy(true);
    setRowError('');
    try {
      const parsed = parseImportedWorldbookJson(await file.text(), file.name);
      await api.writeWorldbook(parsed.name, parsed.entries);
      invalidateBooks();
      props.notify?.(`已导入世界书「${parsed.name}」（${parsed.entries.length} 条）`);
      props.onOpenWorldbook(parsed.name);
    } catch (reason) {
      setRowError(`导入世界书 JSON 失败：${String(reason)}`);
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
    setRowError('');
    try {
      await api.deleteWorldbook(name);
      invalidateBooks();
      props.notify?.(`已删除世界书「${name}」`);
    } catch (reason) {
      setRowError(`删除世界书失败：${String(reason)}`);
    } finally {
      setBooksBusy(false);
    }
  };

  const emptyState = (Icon: typeof BookOpen, title: string, children?: ReactNode) => (
    <div className="sidebar-empty">
      <Icon size={22} />
      <span>{title}</span>
      {children && <div className="sidebar-empty-actions">{children}</div>}
    </div>
  );

  const actions = (() => {
    const { onImportChat } = props;
    if (section === 'chats') {
      return <div className="sidebar-actions">
        <button className="primary" {...uia(UIA_IDS.sidebar.newChat, '新建对话')} onClick={props.onNewChat} disabled={!props.selectedCardId} title={props.selectedCardId ? undefined : '先在左侧选择一张角色卡'}><Plus size={16} />新建对话</button>
        {onImportChat && (
          <button className="icon-button" aria-label="导入 JSONL 对话" title="导入 JSONL 对话" disabled={!props.selectedCardId} onClick={() => void onImportChat()}><Import size={16} /></button>
        )}
      </div>;
    }
    if (section === 'cards') {
      return <div className="sidebar-actions">
        <button className="secondary" {...uia(UIA_IDS.sidebar.importCard, '导入角色卡')} onClick={() => void props.onImport()}><Import size={16} />导入角色卡</button>
      </div>;
    }
    if (section === 'books') {
      return bookCreateOpen
        ? <div className="sidebar-book-create">
          <input
            autoFocus
            value={newBookName}
            onChange={(event) => setNewBookName(event.target.value)}
            onKeyDown={(event) => {
              if (isSubmitEnter(event)) void createBook();
              if (event.key === 'Escape') { setBookCreateOpen(false); setNewBookName(''); }
            }}
            placeholder="世界书名称"
            aria-label="新世界书名字"
          />
          <button className="primary" disabled={booksBusy} onClick={() => void createBook()}><Plus size={15} />创建</button>
          <button className="secondary" onClick={() => { setBookCreateOpen(false); setNewBookName(''); }}>取消</button>
        </div>
        : <div className="sidebar-actions">
          <button className="secondary" disabled={booksBusy} onClick={() => setBookCreateOpen(true)}><Plus size={15} />新建世界书</button>
          <button className="icon-button" aria-label="导入世界书 JSON" title="导入世界书 JSON" disabled={booksBusy} onClick={() => bookFileRef.current?.click()}><Upload size={16} /></button>
        </div>;
    }
    return null;
  })();

  const searchable = section === 'chats' || section === 'cards';

  return <aside className="sidebar" {...uia(UIA_IDS.sidebar.root, '侧栏')}>
    <nav className="sidebar-nav" role="tablist" aria-label="主导航" {...uia(UIA_IDS.sidebar.nav, '主导航')}>
      {SECTIONS.map(({ id, label, Icon }) => (
        <button
          key={id}
          type="button"
          role="tab"
          aria-selected={section === id}
          className={section === id ? 'on' : ''}
          {...uia(`${UIA_IDS.sidebar.navPrefix}${id}`, label)}
          onClick={() => switchSection(id)}
        >
          <Icon size={16} />
          <span>{label}</span>
        </button>
      ))}
    </nav>
    {actions}
    {searchable && <label className="search-field"><Search size={15} /><input {...uia(UIA_IDS.sidebar.search, section === 'cards' ? '搜索角色与标签' : '搜索对话')} value={query} onChange={(event) => setQuery(event.target.value)} placeholder={section === 'cards' ? '搜索角色与标签' : '搜索对话'} /></label>}
    {rowError && <p className="error-banner" style={{ margin: '4px 12px 8px' }}>{rowError}<button onClick={() => setRowError('')}>×</button></p>}
    <div className="sidebar-scroll">
      {section === 'chats' && <>
        <div className="section-label"><span>对话</span><span>{chats.length}</span></div>
        <div className="chat-list" {...uia(UIA_IDS.sidebar.chats, '对话列表')}>
          {chats.length === 0 && emptyState(MessageSquare, '暂无对话', <button className="secondary" onClick={() => switchSection('cards')}>去角色卡开局</button>)}
          {chats.map((chat) => {
            const owner = cardById.get(chat.cardId);
            const renaming = renamingId === chat.id;
            return <div key={chat.id} className={`chat-row ${chat.id === props.currentChatId ? 'selected' : ''}`} style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              {renaming ? <>
                <MessageSquare size={15} />
                <input
                  autoFocus
                  value={renameDraft}
                  onChange={(event) => setRenameDraft(event.target.value)}
                  onKeyDown={(event) => {
                    if (isSubmitEnter(event)) void commitRename(chat);
                    if (event.key === 'Escape') cancelRename();
                  }}
                  style={{ minWidth: 0, flex: 1, height: 28, padding: '0 8px', background: 'var(--input-bg)', border: '1px solid var(--line)', borderRadius: 6, color: 'var(--text)', fontSize: 'var(--fs-body)' }}
                />
                <span style={{ display: 'flex', gap: 3 }}>
                  <button className="row-action edit" style={{ display: 'grid' }} title="保存新标题" onClick={() => void commitRename(chat)}><Check size={14} /></button>
                  <button className="row-action" style={{ display: 'grid' }} title="取消" onClick={cancelRename}><X size={14} /></button>
                </span>
              </> : <>
                <button className="card-main" onClick={() => props.onSelectChat(chat)} style={{ flex: 1, minWidth: 0 }}>
                  <MessageSquare size={15} />
                  <span className="chat-row-copy"><strong>{chat.title}</strong><small>{owner ? `${owner.name} · ${chat.floors} 楼` : `${chat.floors} 楼`}</small></span>
                </button>
                <div className="chat-row-actions">
                  <button className="row-action edit" style={{ display: 'grid' }} aria-label={`重命名对话 ${chat.title}`} title="重命名对话" onClick={() => startRename(chat)}><Pencil size={14} /></button>
                  <button className="row-action" style={{ display: 'grid' }} aria-label={`删除对话 ${chat.title}`} title="删除对话及其全部消息" onClick={() => void removeChat(chat)}><Trash2 size={14} /></button>
                </div>
              </>}
            </div>;
          })}
        </div>
      </>}

      {section === 'cards' && <>
        {resumeChat && <button className="sidebar-resume" onClick={() => props.onSelectChat(resumeChat)}>
          <span className="sidebar-resume-copy"><small>继续上次</small><strong>{cardById.get(resumeChat.cardId)?.name ?? resumeChat.title}</strong></span>
        </button>}
        <div className="section-label"><span>角色卡</span><span>{cards.length}</span></div>
        <div className="card-list" {...uia(UIA_IDS.sidebar.cards, '角色卡列表')}>
          {cards.map((card) => {
            const meta = [card.creator, card.tags.slice(0, 2).join(' / ')].filter(Boolean).join(' · ');
            return <div key={card.id} className={`card-row ${card.id === props.selectedCardId ? 'selected' : ''}`}>
              <button className="card-main" onClick={() => props.onSelectCard(card)}>
                <span className="card-avatar">{props.covers[card.id] ? <img src={props.covers[card.id]} alt="" /> : card.name.slice(0, 1)}</span>
                <span className="card-copy"><strong>{card.name}</strong>{meta && <small>{meta}</small>}</span>
              </button>
              <button className="row-action edit" aria-label={`编辑 ${card.name}`} title="编辑角色档案、世界书与正则" onClick={() => props.onEditCard(card)}><Settings2 size={14} /></button>
              <button className="row-action" aria-label={`删除 ${card.name}`} title="删除角色卡及其对话" onClick={() => props.onDeleteCard(card)}><Trash2 size={14} /></button>
            </div>;
          })}
          {!cards.length && emptyState(
            BookOpen,
            props.cards.length ? '没有匹配的角色卡' : '暂无角色卡',
            props.cards.length
              ? <button className="secondary" onClick={() => setQuery('')}>清空搜索</button>
              : <button className="secondary" onClick={() => void props.onImport()}><Import size={15} />导入角色卡</button>,
          )}
        </div>
      </>}

      {section === 'bench' && <>
        <div className="section-label"><span>可改造角色卡</span><span>{props.cards.length}</span></div>
        <div className="card-list" {...uia(UIA_IDS.sidebar.bench, '工作台角色卡列表')}>
          {props.cards.length === 0 && emptyState(Wand2, '暂无可改造角色卡', <>
            <button className="primary" onClick={() => void props.onImport()}><Import size={15} />导入角色卡</button>
            <button className="secondary" onClick={() => switchSection('cards')}>去角色卡</button>
          </>)}
          {props.cards.map((card) => {
            const meta = card.tags.slice(0, 2).join(' / ');
            return <div key={card.id} className="card-row">
              <button className="card-main" onClick={() => props.onOpenWorkbench(card)}>
                <span className="card-avatar">{props.covers[card.id] ? <img src={props.covers[card.id]} alt="" /> : card.name.slice(0, 1)}</span>
                <span className="card-copy"><strong>{card.name}</strong>{meta && <small>{meta}</small>}</span>
              </button>
              <ChevronRight size={16} className="muted" />
            </div>;
          })}
        </div>
      </>}

      {section === 'books' && <>
        <input ref={bookFileRef} type="file" accept=".json,application/json" style={{ display: 'none' }} onChange={(event) => void importBookJson(event)} />
        <div className="section-label"><span>世界书</span><span>{books.length}</span></div>
        <div className="card-list" {...uia(UIA_IDS.sidebar.books, '世界书列表')}>
          {books.length === 0 && emptyState(BookOpen, '暂无世界书', <button className="secondary" disabled={booksBusy} onClick={() => bookFileRef.current?.click()}><Upload size={15} />导入世界书 JSON</button>)}
          {books.map((book) => <div key={book.name} className="card-row">
            <button className="card-main" onClick={() => props.onOpenWorldbook(book.name)}>
              <BookOpen size={15} />
              <span className="card-copy"><strong>{book.name}</strong></span>
              <small className="mono card-row-count">{book.entries} 条</small>
            </button>
            <ChevronRight size={16} className="muted" />
            <button className="row-action" aria-label={`删除世界书 ${book.name}`} title={`删除世界书 ${book.name}`} disabled={booksBusy} onClick={() => void deleteBook(book.name)}><Trash2 size={14} /></button>
          </div>)}
        </div>
      </>}
    </div>
    <div className="sidebar-foot">
      <button className="sidebar-settings" {...uia(UIA_IDS.sidebar.settings, '设置与 API Key')} onClick={props.onOpenSettings}><Settings2 size={15} />设置与 API Key</button>
    </div>
  </aside>;
}
