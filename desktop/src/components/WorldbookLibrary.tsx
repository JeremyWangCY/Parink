import { useEffect, useState } from 'react';
import { BookOpen, Plus, Save, Trash2, X } from './icons';
import { api } from '../lib/api';
import { WorldEntryFields } from './WorldEntryFields';
import {
  addWorldEntry, boundUsageCards, deleteWorldEntry, emptyWorldEntry, nextEntryId,
  parseBinding, summarizeWorldbook, toggleAdditional, updateWorldEntry,
} from '../lib/worldbook';
import type { WorldEntry, WorldbookBinding, WorldbookDetail, WorldbookSummary, WorldbookUsage } from '../types';

interface Props {
  open: boolean;
  onClose: () => void;
  notify: (message: string) => void;
}

type Tab = 'entries' | 'bindings';


export function WorldbookLibrary({ open, onClose, notify }: Props) {
  const [books, setBooks] = useState<WorldbookSummary[]>([]);
  const [detail, setDetail] = useState<WorldbookDetail | null>(null);
  const [entries, setEntries] = useState<WorldEntry[]>([]);
  const [selectedEntry, setSelectedEntry] = useState(0);
  const [usage, setUsage] = useState<WorldbookUsage | null>(null);
  const [tab, setTab] = useState<Tab>('entries');
  const [newName, setNewName] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  const refreshBooks = async () => setBooks(await api.listWorldbooks());

  useEffect(() => {
    if (!open) return;
    setError(''); setDetail(null); setUsage(null); setNewName(''); setTab('entries');
    void refreshBooks().catch((reason) => setError(`读取世界书列表失败：${String(reason)}`));
  }, [open]);

  const loadUsage = async (name: string) => {
    setUsage(await api.worldbookUsage(name));
  };

  const openBook = async (name: string) => {
    setBusy(true); setError('');
    try {
      const [next, nextUsage] = await Promise.all([api.readWorldbook(name), api.worldbookUsage(name)]);
      if (!next) {
        setError(`世界书「${name}」不存在`);
        setDetail(null); setUsage(null); setEntries([]);
        await refreshBooks();
        return;
      }
      setDetail(next); setEntries(next.entries); setSelectedEntry(0);
      setUsage(nextUsage); setTab('entries');
    } catch (reason) {
      setError(`读取世界书失败：${String(reason)}`);
    } finally {
      setBusy(false);
    }
  };

  const createBook = async () => {
    const name = newName.trim();
    if (!name) { setError('世界书名字不能为空'); return; }
    setBusy(true); setError('');
    try {
      if (books.some((book) => book.name === name)) {
        await openBook(name);
        setNewName('');
        notify(`世界书「${name}」已存在，已打开`);
        return;
      }
      await api.writeWorldbook(name, []);
      setNewName('');
      await refreshBooks();
      await openBook(name);
      notify(`已创建世界书「${name}」`);
    } catch (reason) {
      setError(`创建世界书失败：${String(reason)}`);
    } finally {
      setBusy(false);
    }
  };

  const saveBook = async () => {
    if (!detail) return;
    setBusy(true); setError('');
    try {
      const saved = await api.writeWorldbook(detail.name, entries);
      setDetail(saved); setEntries(saved.entries);
      setSelectedEntry((current) => Math.min(current, Math.max(0, saved.entries.length - 1)));
      await refreshBooks();
      notify(`世界书「${saved.name}」已保存（${saved.entries.length} 条）`);
    } catch (reason) {
      setError(`保存世界书失败：${String(reason)}`);
    } finally {
      setBusy(false);
    }
  };

  const deleteBook = async (name: string) => {
    if (!window.confirm(`删除世界书「${name}」及其全部条目？角色卡上的绑定记录会保留但指向已删除的书。`)) return;
    setBusy(true); setError('');
    try {
      await api.deleteWorldbook(name);
      if (detail?.name === name) { setDetail(null); setEntries([]); setUsage(null); }
      await refreshBooks();
      notify(`已删除世界书「${name}」`);
    } catch (reason) {
      setError(`删除世界书失败：${String(reason)}`);
    } finally {
      setBusy(false);
    }
  };

  const toggleBinding = async (cardId: string, book: string) => {
    setError('');
    try {
      const current = parseBinding(await api.getWorldbookBinding(cardId));
      const next: WorldbookBinding = toggleAdditional(current, book);
      await api.setWorldbookBinding(cardId, next);
      await loadUsage(book);
      notify(`已${next.additional.includes(book) ? '挂载' : '取下'}世界书「${book}」`);
    } catch (reason) {
      setError(`保存绑定失败：${String(reason)}`);
    }
  };

  const patchEntry = (patch: Partial<WorldEntry>) => {
    setEntries((current) => updateWorldEntry(current, selectedEntry, patch));
  };
  const addEntry = () => {
    const next = emptyWorldEntry(nextEntryId(entries), `条目 ${entries.length + 1}`);
    setEntries((current) => addWorldEntry(current, next));
    setSelectedEntry(entries.length);
  };
  const removeEntry = () => {
    setEntries((current) => deleteWorldEntry(current, selectedEntry));
    setSelectedEntry((current) => Math.max(0, current - 1));
  };

  if (!open) return null;
  const entry = entries[selectedEntry] ?? null;
  const boundCards = boundUsageCards(usage?.cards ?? []);

  return <div className="card-studio-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
    <section className="card-studio worldbook-library" role="dialog" aria-modal="true" aria-label="世界书库">
      <aside className="card-studio-rail">
        <header><span className="eyebrow">WORLDBOOK LIBRARY</span><h1>世界书库</h1><p>{books.length} 本 · 独立于角色卡文件</p></header>
        <div className="worldbook-create">
          <input value={newName} onChange={(event) => setNewName(event.target.value)} onKeyDown={(event) => { if (event.key === 'Enter') void createBook(); }} placeholder="新世界书名字" />
          <button className="primary" disabled={busy} onClick={() => void createBook()}><Plus size={14} />新建</button>
        </div>
        <div className="worldbook-books">
          {books.map((book) => <div className={`worldbook-book-row ${detail?.name === book.name ? 'selected' : ''}`} key={book.name}>
            <button className="worldbook-book" onClick={() => void openBook(book.name)} title={summarizeWorldbook(book.name, book.entries)}>
              <span><strong>{book.name}</strong><small>{book.entries} 条</small></span>
            </button>
            <button className="row-action" title="删除这本世界书" onClick={() => void deleteBook(book.name)}><Trash2 size={14} /></button>
          </div>)}
          {!books.length && <div className="sidebar-empty"><BookOpen size={22} /><span>新建或从 CardStudio 打开编辑</span></div>}
        </div>
        <footer><button onClick={onClose}><X size={15} />关闭</button></footer>
      </aside>
      <main className="card-studio-main">
        <header className="settings-title">
          <div><span className="eyebrow">WORLDBOOK</span><h2>{detail?.name || '选择一本世界书'}</h2></div>
          <div className="worldbook-title-actions">
            {detail && <><button className={tab === 'entries' ? 'active' : ''} onClick={() => setTab('entries')}><BookOpen size={14} />条目</button>
              <button className={tab === 'bindings' ? 'active' : ''} onClick={() => setTab('bindings')}><BookOpen size={14} />绑定关系</button></>}
            <button className="icon-button" onClick={onClose}><X size={19} /></button>
          </div>
        </header>
        {error && <p className="error-banner">{error}<button onClick={() => setError('')}>×</button></p>}
        {!detail && <div className="card-studio-scroll"><div className="empty-state"><BookOpen size={34} /><h3>世界书库</h3><p>左侧列出全部独立世界书。新建或打开一本后，可查看/编辑/新增/删除条目，并设置它绑定到哪些角色卡。</p></div></div>}
        {detail && tab === 'entries' && <div className="world-editor">
          <div className="card-studio-scroll">
            <div className="world-settings">
              <label>世界书名称<input value={detail.name} readOnly /></label>
              <span className="muted small">{entries.length} 条 · 保存后写入独立文件</span>
              <button onClick={addEntry}><Plus size={14} />新增条目</button>
              <button className="primary" disabled={busy} onClick={() => void saveBook()}><Save size={14} />{busy ? '保存中…' : '保存世界书'}</button>
            </div>
            <div className="world-list">{entries.map((item, index) => <button key={`${item.id ?? 'new'}-${index}`} className={index === selectedEntry ? 'active' : ''} onClick={() => setSelectedEntry(index)}><span>{item.enabled ? '●' : '○'}</span><strong>{item.comment || `条目 ${index + 1}`}</strong><small>{item.constant ? '常驻' : item.keys.join(', ') || '无关键词'}</small></button>)}</div>
          </div>
          <div className="world-detail">{entry ? <>
            <WorldEntryFields entry={entry} onPatch={patchEntry} />
            <button className="danger-button" onClick={removeEntry}><Trash2 size={14} />删除条目</button>
          </> : <div className="empty-state"><BookOpen size={34} /><h3>世界书为空</h3><p>新增条目；格式与角色卡 character_book 完全一致。</p></div>}</div>
        </div>}
        {detail && tab === 'bindings' && <div className="card-studio-scroll worldbook-bindings">
          <div className="info-note">绑定按角色卡保存；对话通过所属角色卡间接绑定，没有单独对话绑定文件。主世界书默认取卡内置书名，空时用卡名。</div>
          <div className="panel-heading"><span>角色卡与对话</span><span>{boundCards.length} 张卡绑定</span></div>
          {(usage?.cards ?? []).map((card) => <article className={`worldbook-binding-card ${card.primary || card.additional ? 'bound' : ''}`} key={card.cardId}>
            <header>
              <div><strong>{card.cardName}</strong><small>主世界书：{card.primaryName}</small></div>
              <span className="binding-badge">{card.primary ? '主世界书' : card.additional ? '附加世界书' : '未绑定'}</span>
            </header>
            <label className="switch-row world-binding-row">
              <span><strong>作为附加世界书</strong><small>{card.primary ? '这本书已经是该卡的主世界书' : '勾选后写入 worldbooks/bindings/<卡 id>.json'}</small></span>
              <input type="checkbox" checked={card.primary || card.additional} disabled={card.primary} onChange={() => void toggleBinding(card.cardId, detail.name)} />
            </label>
            {(card.primary || card.additional) && <div className="worldbook-chats">
              <span className="muted small">对话 {card.chats.length}</span>
              {card.chats.length === 0 ? <p className="muted small">这张卡还没有对话。</p> : card.chats.map((chat) => <div key={chat.id}><strong>{chat.title}</strong><small>{chat.id.slice(0, 8)} · {chat.floors} 楼</small></div>)}
            </div>}
          </article>)}
          {!usage && <p className="muted">正在读取绑定关系…</p>}
          {usage?.cards.length === 0 && <p className="muted">还没有导入角色卡。</p>}
        </div>}
      </main>
    </section>
  </div>;
}
