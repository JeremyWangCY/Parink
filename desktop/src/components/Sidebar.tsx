import { useEffect, useMemo, useState } from 'react';
import { BookOpen, Check, Import, MessageSquare, Pencil, Plus, Search, Settings2, Trash2, X } from './icons';
import { useConfirm } from './ConfirmDialog';
import { api } from '../lib/api';
import { clearChatDraft } from '../lib/chatDraft';
import type { CardSummary, ChatSummary } from '../types';
import { uia, UIA_IDS } from '../lib/uia';

interface Props {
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
  onOpenWorldbooks: () => void;
  /** 对话列表被本组件改动后通知上层刷新（可选；未传入时本组件只更新本地列表）。 */
  onChatsChanged?: () => void;
  /** 当前选中对话被删除时通知上层清空对话视图。 */
  onCurrentChatDeleted?: () => void;
  notify?: (message: string) => void;
}

export function Sidebar(props: Props) {
  const confirm = useConfirm();
  const [query, setQuery] = useState('');
  const cards = useMemo(() => props.cards.filter((card) => `${card.name} ${card.creator} ${card.tags.join(' ')}`.toLowerCase().includes(query.toLowerCase())), [props.cards, query]);
  const [localChats, setLocalChats] = useState<ChatSummary[]>(props.chats);
  const [renamingId, setRenamingId] = useState<string | null>(null);
  const [renameDraft, setRenameDraft] = useState('');
  const [rowError, setRowError] = useState('');

  useEffect(() => { setLocalChats(props.chats); }, [props.chats]);

  const chats = useMemo(() => localChats.filter((chat) => chat.title.toLowerCase().includes(query.toLowerCase())), [localChats, query]);

  const refreshChats = async () => {
    if (!props.selectedCardId) return;
    try {
      const next = await api.listChats(props.selectedCardId);
      setLocalChats(next);
      props.onChatsChanged?.();
    } catch (reason) {
      setRowError(String(reason));
    }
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

  return <aside className="sidebar" {...uia(UIA_IDS.sidebar.root, '侧栏')}>
    <div className="sidebar-actions">
      <button className="primary" {...uia(UIA_IDS.sidebar.newChat, '新建对话')} onClick={props.onNewChat} disabled={!props.selectedCardId}><Plus size={16} />新建对话</button>
      <button className="icon-button" {...uia(UIA_IDS.sidebar.importCard, '导入角色卡')} title="导入 JSON / PNG 角色卡" onClick={() => void props.onImport()}><Import size={17} /></button>
    </div>
    <button className="secondary settings-entry" {...uia(UIA_IDS.sidebar.settings, '设置与 API Key')} onClick={props.onOpenSettings}><Settings2 size={15} />设置与 API Key</button>
    <button className="secondary settings-entry" {...uia(UIA_IDS.sidebar.worldbooks, '世界书库')} onClick={props.onOpenWorldbooks}><BookOpen size={15} />世界书库</button>
    <label className="search-field"><Search size={15} /><input {...uia(UIA_IDS.sidebar.search, '搜索角色与标签')} value={query} onChange={(event) => setQuery(event.target.value)} placeholder="搜索角色与标签" /></label>
    <div className="sidebar-scroll">
      <div className="section-label"><span>角色卡</span><span>{cards.length}</span></div>
      <div className="card-list" {...uia(UIA_IDS.sidebar.cards, '角色卡列表')}>
        {cards.map((card) => <div key={card.id} className={`card-row ${card.id === props.selectedCardId ? 'selected' : ''}`}>
          <button className="card-main" onClick={() => props.onSelectCard(card)}>
            <span className="card-avatar">{props.covers[card.id] ? <img src={props.covers[card.id]} alt="" /> : card.name.slice(0, 1)}</span>
            <span className="card-copy"><strong>{card.name}</strong><small>{card.creator || '未知作者'} · {card.tags.slice(0, 2).join(' / ') || '未分类'}</small></span>
          </button>
          <button className="row-action edit" aria-label={`编辑 ${card.name}`} title="编辑角色档案、世界书与正则" onClick={() => props.onEditCard(card)}><Settings2 size={14} /></button>
          <button className="row-action" aria-label={`删除 ${card.name}`} title="删除角色卡及其对话" onClick={() => props.onDeleteCard(card)}><Trash2 size={14} /></button>
        </div>)}
        {!cards.length && <div className="sidebar-empty"><BookOpen size={22} /><span>导入一张 SillyTavern 角色卡开始</span></div>}
      </div>
      {props.selectedCardId && <>
        <div className="section-label chats-label">
          <span>对话</span>
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
            {props.onImportChat && (
              <button
                className="icon-button"
                style={{ width: 22, height: 22 }}
                aria-label="导入 JSONL 对话"
                title="导入 JSONL 对话"
                onClick={() => void props.onImportChat!()}
              >
                <Import size={13} />
              </button>
            )}
            <span>{chats.length}</span>
          </span>
        </div>
        {rowError && <p className="error-banner" style={{ margin: '4px 9px' }}>{rowError}<button onClick={() => setRowError('')}>×</button></p>}
        <div className="chat-list" {...uia(UIA_IDS.sidebar.chats, '对话列表')}>{chats.map((chat) => {
          const renaming = renamingId === chat.id;
          return <div key={chat.id} className={`chat-row ${chat.id === props.currentChatId ? 'selected' : ''}`} style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            {renaming ? <>
              <MessageSquare size={15} />
              <input
                autoFocus
                value={renameDraft}
                onChange={(event) => setRenameDraft(event.target.value)}
                onKeyDown={(event) => {
                  if (event.key === 'Enter') void commitRename(chat);
                  if (event.key === 'Escape') cancelRename();
                }}
                style={{ minWidth: 0, flex: 1, height: 28, padding: '0 8px', background: '#26272a', border: '1px solid var(--line)', borderRadius: 6, color: 'var(--text)', fontSize: 'var(--fs-body)' }}
              />
              <span style={{ display: 'flex', gap: 3 }}>
                <button className="row-action edit" style={{ display: 'grid' }} title="保存新标题" onClick={() => void commitRename(chat)}><Check size={14} /></button>
                <button className="row-action" style={{ display: 'grid' }} title="取消" onClick={cancelRename}><X size={14} /></button>
              </span>
            </> : <>
              <button className="card-main" onClick={() => props.onSelectChat(chat)} style={{ flex: 1, minWidth: 0 }}>
                <MessageSquare size={15} />
                <span className="chat-row-copy"><strong>{chat.title}</strong><small>{chat.preview?.slice(0, 46) || '暂无消息'}</small></span>
              </button>
              <div className="chat-row-actions">
                <button className="row-action edit" style={{ display: 'grid' }} title="重命名对话" onClick={() => startRename(chat)}><Pencil size={14} /></button>
                <button className="row-action" style={{ display: 'grid' }} title="删除对话及其全部消息" onClick={() => void removeChat(chat)}><Trash2 size={14} /></button>
              </div>
              <em className="chat-row-count">{chat.floors}</em>
            </>}
          </div>;
        })}</div>
      </>}
    </div>
    <div className="sidebar-footer"><span className="status-dot" />{/Android/i.test(navigator.userAgent) ? 'Android' : /Mac/i.test(navigator.userAgent) ? 'macOS' : /Linux/i.test(navigator.userAgent) ? 'Linux' : 'Windows'} · Rust Core</div>
  </aside>;
}
