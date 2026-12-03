import { useEffect, useMemo, useRef, useState, type ChangeEvent } from 'react';
import { BookOpen, ChevronLeft, Copy, Download, Plus, Save, Search, Trash2, Upload, X } from './icons';
import { useConfirm } from './ConfirmDialog';
import { MultiSelect } from './MultiSelect';
import { Segmented } from './Segmented';
import { StatusLight } from './StatusLight';
import { api } from '../lib/api';
import { useMobile } from '../lib/useMobile';
import { useBackHandler, useEscapeKey } from '../lib/backStack';
import { WorldEntryFields } from './WorldEntryFields';
import {
  addWorldEntry, boundUsageCards, deleteWorldEntry, duplicateWorldEntry, emptyWorldEntry,
  exportWorldbookJson, filterWorldEntries, nextEntryId, parseBinding, parseImportedWorldbookJson,
  summarizeWorldbook, toggleAdditional, updateWorldEntry, type WorldEntryFilter,
} from '../lib/worldbook';
import type { WorldEntry, WorldbookBinding, WorldbookDetail, WorldbookSummary, WorldbookUsage } from '../types';
import { isSubmitEnter } from '../lib/ime';

interface Props {
  open: boolean;
  initialBookName?: string | null;
  onBooksChanged?: () => void;
  onClose: () => void;
  notify: (message: string) => void;
}

type Tab = 'entries' | 'bindings';
type MobileStep = 'books' | 'entries' | 'detail';

export function WorldbookLibrary({ open, initialBookName, onBooksChanged, onClose, notify }: Props) {
  const confirm = useConfirm();
  const isMobile = useMobile();
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const [books, setBooks] = useState<WorldbookSummary[]>([]);
  const [detail, setDetail] = useState<WorldbookDetail | null>(null);
  const [entries, setEntries] = useState<WorldEntry[]>([]);
  const [dirty, setDirty] = useState(false);
  const [selectedEntry, setSelectedEntry] = useState(0);
  const [search, setSearch] = useState('');
  const [filter, setFilter] = useState<WorldEntryFilter>('all');
  const [usage, setUsage] = useState<WorldbookUsage | null>(null);
  const [tab, setTab] = useState<Tab>('entries');
  const [mobileStep, setMobileStep] = useState<MobileStep>('books');
  const [newName, setNewName] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  const refreshBooks = async () => {
    setBooks(await api.listWorldbooks());
    onBooksChanged?.();
  };

  useEffect(() => {
    if (!open) return;
    setError(''); setDetail(null); setUsage(null); setNewName(''); setTab('entries');
    setSearch(''); setFilter('all'); setDirty(false);
    setMobileStep(initialBookName ? 'entries' : 'books');
    void api.listWorldbooks().then(setBooks).catch((reason) => setError(`读取世界书列表失败：${String(reason)}`));
    if (initialBookName) {
      setBusy(true);
      void Promise.all([api.readWorldbook(initialBookName), api.worldbookUsage(initialBookName)])
        .then(([next, nextUsage]) => {
          if (!next) {
            setError(`世界书「${initialBookName}」不存在`);
            setMobileStep('books');
            return;
          }
          setDetail(next); setEntries(next.entries); setSelectedEntry(0); setDirty(false);
          setUsage(nextUsage); setTab('entries'); setMobileStep('entries');
        })
        .catch((reason) => setError(`读取世界书失败：${String(reason)}`))
        .finally(() => setBusy(false));
    }
  }, [open, initialBookName]);

  const handleBack = () => {
    if (isMobile && mobileStep === 'detail') {
      setMobileStep('entries');
    } else if (isMobile && mobileStep === 'entries' && !initialBookName) {
      setMobileStep('books');
    } else {
      onClose();
    }
  };
  useBackHandler(open, handleBack);
  useEscapeKey(open, handleBack);

  const loadUsage = async (name: string) => {
    setUsage(await api.worldbookUsage(name));
  };

  const openBook = async (name: string) => {
    if (dirty && detail && detail.name !== name) {
      const ok = await confirm({
        title: '未保存的改动',
        message: `世界书「${detail.name}」有未保存的修改，确定放弃并切换？`,
        confirmLabel: '放弃并切换',
        tone: 'danger',
      });
      if (!ok) return;
    }
    setBusy(true); setError('');
    try {
      const [next, nextUsage] = await Promise.all([api.readWorldbook(name), api.worldbookUsage(name)]);
      if (!next) {
        setError(`世界书「${name}」不存在`);
        setDetail(null); setUsage(null); setEntries([]); setDirty(false);
        await refreshBooks();
        return;
      }
      setDetail(next); setEntries(next.entries); setSelectedEntry(0); setDirty(false);
      setSearch(''); setFilter('all');
      setUsage(nextUsage); setTab('entries'); setMobileStep('entries');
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

  const importJsonFile = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) return;
    setBusy(true); setError('');
    try {
      const text = await file.text();
      const parsed = parseImportedWorldbookJson(text, file.name);
      await api.writeWorldbook(parsed.name, parsed.entries);
      await refreshBooks();
      setDirty(false);
      await openBook(parsed.name);
      notify(`已导入世界书「${parsed.name}」（${parsed.entries.length} 条）`);
    } catch (reason) {
      setError(`导入世界书 JSON 失败：${String(reason)}`);
    } finally {
      setBusy(false);
    }
  };

  const exportJsonFile = () => {
    if (!detail) return;
    const json = exportWorldbookJson(detail.name, entries);
    const blob = new Blob([json], { type: 'application/json;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `${detail.name}.json`;
    a.click();
    URL.revokeObjectURL(url);
    notify(`已导出「${detail.name}.json」`);
  };

  const saveBook = async () => {
    if (!detail) return;
    setBusy(true); setError('');
    try {
      const saved = await api.writeWorldbook(detail.name, entries);
      setDetail(saved); setEntries(saved.entries); setDirty(false);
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
    const confirmed = await confirm({
      title: '删除世界书',
      message: `删除世界书「${name}」及其全部条目？角色卡上的关联绑定将变为无效引用。`,
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    setBusy(true); setError('');
    try {
      await api.deleteWorldbook(name);
      if (detail?.name === name) { setDetail(null); setEntries([]); setUsage(null); setDirty(false); setMobileStep('books'); }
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
    setDirty(true);
  };
  const addEntry = () => {
    const next = emptyWorldEntry(nextEntryId(entries), `条目 ${entries.length + 1}`);
    setEntries((current) => addWorldEntry(current, next));
    setSelectedEntry(entries.length);
    setDirty(true);
    if (isMobile) setMobileStep('detail');
  };
  const cloneEntry = () => {
    const res = duplicateWorldEntry(entries, selectedEntry);
    setEntries(res.entries);
    setSelectedEntry(res.nextIndex);
    setDirty(true);
  };
  const removeEntry = () => {
    setEntries((current) => deleteWorldEntry(current, selectedEntry));
    setSelectedEntry((current) => Math.max(0, current - 1));
    setDirty(true);
    if (isMobile) setMobileStep('entries');
  };

  const filtered = useMemo(() => filterWorldEntries(entries, search, filter), [entries, search, filter]);

  if (!open) return null;
  const entry = entries[selectedEntry] ?? null;
  const usageCards = Array.isArray(usage?.cards) ? usage.cards : null;
  const boundCards = boundUsageCards(usageCards ?? []);
  const showRail = !isMobile || mobileStep === 'books';
  const showMain = !isMobile || mobileStep !== 'books';
  const showListCol = !isMobile || mobileStep === 'entries';
  const showDetailCol = !isMobile || mobileStep === 'detail';

  return <div className="card-studio-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
    <section className={`card-studio worldbook-library ${isMobile ? 'mobile' : ''}`} role="dialog" aria-modal="true" aria-label="世界书库">
      <input ref={fileInputRef} type="file" accept=".json,application/json" style={{ display: 'none' }} onChange={(e) => void importJsonFile(e)} />
      {showRail && (
        <aside className="card-studio-rail">
          <header className="worldbook-rail-head">
            <div>
              <h1>世界书库</h1>
              <p>{books.length} 本</p>
            </div>
            {isMobile && <button className="icon-button" aria-label="关闭" onClick={onClose}><X size={19} /></button>}
          </header>
          <div className="worldbook-create">
            <input value={newName} onChange={(event) => setNewName(event.target.value)} onKeyDown={(event) => { if (isSubmitEnter(event)) void createBook(); }} placeholder="新世界书名字" />
            <button className="primary" disabled={busy} onClick={() => void createBook()}><Plus size={14} />新建</button>
          </div>
          <div style={{ padding: '0 12px 8px' }}>
            <button className="secondary full" disabled={busy} onClick={() => fileInputRef.current?.click()}><Upload size={14} />导入 JSON</button>
          </div>
          <div className="worldbook-books">
            {books.map((book) => <div className={`worldbook-book-row ${detail?.name === book.name ? 'selected' : ''}`} key={book.name}>
              <button className="worldbook-book" onClick={() => void openBook(book.name)} title={summarizeWorldbook(book.name, book.entries)}>
                <span><strong>{book.name}</strong><small>{book.entries} 条</small></span>
              </button>
              <button className="row-action" title="删除世界书" onClick={() => void deleteBook(book.name)}><Trash2 size={14} /></button>
            </div>)}
            {!books.length && <div className="sidebar-empty"><BookOpen size={22} /><span>新建或导入世界书 JSON</span></div>}
          </div>
          {!isMobile && <footer><button onClick={onClose}><X size={15} />关闭</button></footer>}
        </aside>
      )}
      {showMain && (
        <main className="card-studio-main">
          <header className="settings-title worldbook-appbar">
            <div className="worldbook-appbar-left">
              {isMobile && (
                <button
                  className="icon-button"
                  aria-label="返回"
                  onClick={() => {
                    if (mobileStep === 'detail') setMobileStep('entries');
                    else if (initialBookName) onClose();
                    else setMobileStep('books');
                  }}
                >
                  <ChevronLeft size={18} />
                </button>
              )}
              <h2>
                {isMobile && mobileStep === 'detail'
                  ? (entry?.comment || `条目 ${selectedEntry + 1}`)
                  : (detail?.name || '选择世界书')}
                {dirty ? ' · 未保存' : ''}
              </h2>
            </div>
            <div className="worldbook-appbar-actions">
              {detail && !(isMobile && mobileStep === 'detail') && (
                <button className="icon-button" title="导出 JSON" aria-label="导出 JSON" onClick={exportJsonFile}>
                  <Download size={17} />
                </button>
              )}
              <button className="icon-button" aria-label="关闭" onClick={onClose}><X size={19} /></button>
            </div>
          </header>
          {detail && !(isMobile && mobileStep === 'detail') && (
            <div className="worldbook-subbar">
              <Segmented
                value={tab}
                onChange={(v) => setTab(v as 'entries' | 'bindings')}
                ariaLabel="世界书视图"
                options={[
                  { value: 'entries', label: `条目（${entries.length}）` },
                  { value: 'bindings', label: '绑定关系' },
                ]}
              />
            </div>
          )}
          {error && <p className="error-banner">{error}<button onClick={() => setError('')}>×</button></p>}
          {!detail && <div className="card-studio-scroll"><div className="empty-state"><BookOpen size={34} /><h3>世界书库</h3><p>新建、导入或选择世界书</p></div></div>}
          {detail && tab === 'entries' && <div className="world-editor" style={isMobile ? { gridTemplateColumns: '1fr' } : undefined}>
            {showListCol && (
              <div className="card-studio-scroll">
                <div className="world-settings">
                  <button onClick={addEntry}><Plus size={14} />新增条目</button>
                  <button className="primary" disabled={busy} onClick={() => void saveBook()}><Save size={14} />{busy ? '保存中…' : dirty ? '保存*' : '保存'}</button>
                  <span className="muted small">{filtered.length}/{entries.length} 条</span>
                </div>
                <div className="world-filter-bar" style={{ display: 'flex', flexDirection: 'column', gap: 6, marginBottom: 8 }}>
                  <div style={{ position: 'relative', display: 'flex', alignItems: 'center' }}>
                    <span style={{ position: 'absolute', left: 10, opacity: 0.6, pointerEvents: 'none', display: 'inline-flex' }}><Search size={14} /></span>
                    <input
                      value={search}
                      onChange={(e) => setSearch(e.target.value)}
                      placeholder="搜索备注、关键词或正文…"
                      style={{ width: '100%', paddingLeft: 30 }}
                    />
                  </div>
                  <Segmented
                    compact
                    value={filter}
                    onChange={(v) => setFilter(v as WorldEntryFilter)}
                    ariaLabel="条目筛选"
                    options={[
                      { value: 'all', label: '全部' },
                      { value: 'constant', label: '常驻' },
                      { value: 'keyword', label: '关键词' },
                      { value: 'disabled', label: '已禁用' },
                    ]}
                  />
                </div>
                <div className="world-list">
                  {filtered.map(({ entry: item, index }) => (
                    <button
                      key={`${item.id ?? 'new'}-${index}`}
                      className={`${index === selectedEntry ? 'active' : ''}${item.enabled ? '' : ' is-disabled'}`}
                      style={item.enabled ? undefined : { opacity: 0.55 }}
                      onClick={() => { setSelectedEntry(index); if (isMobile) setMobileStep('detail'); }}
                    >
                      <StatusLight iconOnly light={!item.enabled ? 'off' : item.constant ? 'blue' : 'green'} />
                      <strong>{item.comment || `条目 ${index + 1}`}</strong>
                      <small>{!item.enabled ? '已禁用' : item.constant ? '常驻' : item.keys.join(', ') || '无关键词'}</small>
                    </button>
                  ))}
                  {filtered.length === 0 && <p className="muted small" style={{ padding: 12 }}>没有匹配的条目</p>}
                </div>
              </div>
            )}
            {showDetailCol && (
              <div className="world-detail">{entry ? <>
                <WorldEntryFields entry={entry} onPatch={patchEntry} />
                <div style={{ display: 'flex', gap: 8, marginTop: 8 }}>
                  <button className="secondary" onClick={cloneEntry}><Copy size={14} />复制条目</button>
                  <button className="danger-button" onClick={removeEntry}><Trash2 size={14} />删除条目</button>
                  {isMobile && <button className="primary" style={{ marginLeft: 'auto' }} disabled={busy} onClick={() => void saveBook()}><Save size={14} />保存</button>}
                </div>
              </> : <div className="empty-state"><BookOpen size={34} /><h3>世界书为空</h3><p>新增条目或导入 JSON</p></div>}</div>
            )}
          </div>}
          {detail && tab === 'bindings' && <div className="card-studio-scroll worldbook-bindings">
            <div className="panel-heading"><span>角色卡与对话</span><span>{boundCards.length} 张卡绑定</span></div>
            {!usage && <p className="muted">正在读取绑定关系…</p>}
            {usage && !usageCards && <p className="error-banner">无法读取绑定关系。</p>}
            {usageCards?.length === 0 && <p className="muted">暂无角色卡。</p>}
            {usageCards && usageCards.length > 0 && (
              <MultiSelect
                variant="card"
                ariaLabel={`绑定到世界书「${detail.name}」的角色卡`}
                values={usageCards.filter((card) => card.primary || card.additional).map((card) => card.cardId)}
                options={usageCards.map((card) => ({
                  value: card.cardId,
                  label: card.cardName,
                  meta: `主世界书：${card.primaryName}`,
                  description: card.primary ? '当前为主世界书' : '选择后挂载为附加世界书',
                  badge: card.primary ? '主世界书' : card.additional ? '附加世界书' : '未绑定',
                  disabled: card.primary,
                  footer: (card.primary || card.additional) ? (
                    <div className="worldbook-chats">
                      <span className="muted small">对话 {card.chats.length}</span>
                      {card.chats.length === 0
                        ? <p className="muted small">当前角色卡暂无对话。</p>
                        : card.chats.map((chat) => <div key={chat.id}><strong>{chat.title}</strong><small>{chat.id.slice(0, 8)} · {chat.floors} 楼</small></div>)}
                    </div>
                  ) : undefined,
                }))}
                onChange={(_nextValues, cardId) => void toggleBinding(cardId, detail.name)}
              />
            )}
          </div>}
        </main>
      )}
    </section>
  </div>;
}
