import { useEffect, useState } from 'react';
import { Check, ChevronLeft, ChevronRight, Dices, Download, Images, Info, LoaderCircle, Pencil, RotateCcw, Trash2, X } from '../icons';
import { loadIllustrationData } from '../../lib/illustrationCache';
import { uia, UIA_IDS } from '../../lib/uia';
import type { Illustration } from '../../types';
import { useConfirm } from '../ConfirmDialog';

export function IllustrationStrip({
  chatId,
  records,
  busy,
  onRegenerate,
  onRedraw,
  onReroll,
  onDelete,
  onSelect,
}: {
  chatId: string;
  records: Illustration[];
  busy: boolean;
  onRegenerate: () => Promise<void>;
  onRedraw?: (id: string, prompt: string) => Promise<void>;
  onReroll?: (id: string) => Promise<void>;
  onDelete: (id: string) => Promise<void>;
  onSelect: (id: string) => Promise<void>;
}) {
  const confirm = useConfirm();
  const ordered = [...records].sort((left, right) => left.createdAt - right.createdAt);
  const signature = ordered.map((record) => `${record.id}:${record.selected}`).join('|');
  const [index, setIndex] = useState(0);
  const [src, setSrc] = useState('');
  const [params, setParams] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [redrawDraft, setRedrawDraft] = useState('');
  const [redrawOpen, setRedrawOpen] = useState(false);

  useEffect(() => {
    const chosen = ordered.findIndex((record) => record.selected);
    setIndex(chosen >= 0 ? chosen : Math.max(0, ordered.length - 1));
  }, [signature]);

  const current = ordered[index];

  useEffect(() => {
    setRedrawDraft(current?.prompt ?? '');
    setRedrawOpen(false);
  }, [current?.id]);

  useEffect(() => {
    let active = true;
    setSrc('');
    if (current) {
      void loadIllustrationData(chatId, current.id)
        .then((data) => { if (active) setSrc(data); })
        .catch(() => undefined);
    }
    return () => { active = false; };
  }, [chatId, current?.id]);

  if (!current) return null;

  const move = async (next: number) => {
    if (next < 0 || next >= ordered.length) return;
    setIndex(next);
    setParams(false);
    await onSelect(ordered[next].id);
  };

  const download = () => {
    if (!src) return;
    const anchor = document.createElement('a');
    anchor.href = src;
    anchor.download = `Parink-${current.slot}-${current.id}.png`;
    anchor.click();
  };

  const remove = async () => {
    const confirmed = await confirm({
      title: '删除插图',
      message: '删除当前插图？删除后无法从本地恢复。',
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    setDeleting(true);
    try {
      await onDelete(current.id);
    } finally {
      setDeleting(false);
    }
  };

  return (
    <div className="message-illustrations">
      <div className="illustration-stage">
        {ordered.length > 1 && (
          <button className="illustration-nav" disabled={busy || index <= 0} onClick={() => void move(index - 1)} aria-label="上一张">
            <ChevronLeft size={16} />
          </button>
        )}
        <button className={`illustration-main ${params ? 'open' : ''}`} onClick={() => setParams((value) => !value)} title="查看插图参数">
          {src ? <img src={src} alt={current.prompt.slice(0, 80)} loading="lazy" /> : <span className="illustration-loading"><LoaderCircle size={16} className="spin" /></span>}
        </button>
        {ordered.length > 1 && (
          <button className="illustration-nav" disabled={busy || index >= ordered.length - 1} onClick={() => void move(index + 1)} aria-label="下一张">
            <ChevronRight size={16} />
          </button>
        )}
      </div>
      <div className="illustration-caption">
        <span>插图 {index + 1} / {ordered.length}{current.selected ? ' · 当前' : ''}</span>
        <div className="illustration-actions">
          {onReroll && <button disabled={busy} onClick={() => void onReroll(current.id)}><Dices size={13} />换种子重抽</button>}
          {onRedraw && <button disabled={busy} onClick={() => setRedrawOpen((v) => !v)}><Pencil size={13} />改词重画</button>}
          <button disabled={busy} onClick={() => void onRegenerate()}><RotateCcw size={13} />重新生成</button>
          <button disabled={!src} onClick={download}><Download size={13} />下载</button>
          <button onClick={() => setParams((value) => !value)}><Info size={13} />参数</button>
          <button className="danger" disabled={deleting} onClick={() => void remove()}><Trash2 size={13} />删除</button>
        </div>
      </div>
      {redrawOpen && onRedraw && (
        <div className="message-editor" style={{ marginTop: 6 }}>
          <textarea rows={3} value={redrawDraft} onChange={(e) => setRedrawDraft(e.target.value)} spellCheck={false} />
          <div className="message-editor-actions">
            <button className="text-button" disabled={busy || !redrawDraft.trim()} onClick={() => { setRedrawOpen(false); void onRedraw(current.id, redrawDraft); }}>按新词重画</button>
            <button className="text-button" onClick={() => setRedrawOpen(false)}>取消</button>
          </div>
        </div>
      )}
      {params && (
        <dl className="illustration-params">
          <dt>提示词</dt><dd>{current.prompt || '（无）'}</dd>
          <dt>负面</dt><dd>{current.negative || '（无）'}</dd>
          <dt>模型 / 种子</dt><dd>{current.model || '未知'} · {current.seed ?? '随机'}</dd>
          <dt>楼层 / 槽位</dt><dd>#{current.floor ?? '—'} · {current.slot} · {current.slotId}</dd>
        </dl>
      )}
    </div>
  );
}

export function IllustrationDrawer({
  open,
  chatId,
  records,
  onClose,
  onSelect,
  onReroll,
  onDelete,
  onJumpToMessage,
}: {
  open: boolean;
  chatId: string;
  records: Illustration[];
  onClose: () => void;
  onSelect: (messageId: number, id: string) => Promise<void>;
  onReroll?: (messageId: number, id: string) => Promise<void>;
  onDelete: (messageId: number, id: string) => Promise<void>;
  onJumpToMessage: (messageId: number) => void;
}) {
  const confirm = useConfirm();
  const signature = records.map((record) => record.id).join('|');
  const ordered = [...records].sort((left, right) => left.createdAt - right.createdAt);
  const [active, setActive] = useState<string | null>(null);
  const [images, setImages] = useState<Record<string, string>>({});

  useEffect(() => {
    if (!open) return;
    let alive = true;
    void Promise.all(records.map(async (record) => [record.id, await loadIllustrationData(chatId, record.id)] as const))
      .then((entries) => { if (alive) setImages(Object.fromEntries(entries)); })
      .catch(() => { if (alive) setImages({}); });
    return () => { alive = false; };
  }, [open, chatId, signature]);

  if (!open) return null;

  const current = ordered.find((record) => record.id === active) ?? ordered[ordered.length - 1];
  const src = current ? images[current.id] : '';
  const slotVersions = current
    ? ordered.filter((record) => (current.slotId ? record.slotId === current.slotId : record.id === current.id))
    : [];
  const slotIndex = current ? slotVersions.findIndex((record) => record.id === current.id) : -1;

  const removeCurrent = async () => {
    if (!current) return;
    const confirmed = await confirm({
      title: '删除插图',
      message: '删除这一版插图？删除后无法恢复。',
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    await onDelete(current.messageId ?? 0, current.id);
  };

  return (
    <div className="drawer-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
      <aside className="illustration-drawer" {...uia(UIA_IDS.chat.galleryDrawer, '插图库')}>
        <header>
          <div><h2>本对话插图库</h2><p>{ordered.length} 张</p></div>
          <button className="icon-button" title="关闭插图库" onClick={onClose}><X size={17} /></button>
        </header>
        {current ? (
          <div className="drawer-preview">
            {src ? <img src={src} alt={current.prompt.slice(0, 80)} /> : <span className="drawer-loading"><LoaderCircle size={18} className="spin" />正在读取插图</span>}
          </div>
        ) : (
          <div className="drawer-empty">
            <Images size={28} />
            <strong>暂无插图</strong>
            <span>可在楼层操作点击「配图」，或启用插图插件自动生成。</span>
          </div>
        )}
        {current && slotVersions.length > 1 && (
          <div className="drawer-version-bar">
            <button type="button" className="icon-button" aria-label="上一版插图" disabled={slotIndex <= 0} onClick={() => setActive(slotVersions[slotIndex - 1].id)}><ChevronLeft size={14} /></button>
            <span>第 {slotIndex + 1} / {slotVersions.length} 版{current.selected ? ' · 当前使用' : ' · 历史版本'}</span>
            <button type="button" className="icon-button" aria-label="下一版插图" disabled={slotIndex < 0 || slotIndex >= slotVersions.length - 1} onClick={() => setActive(slotVersions[slotIndex + 1].id)}><ChevronRight size={14} /></button>
          </div>
        )}
        {current && (
          <div className="drawer-actions">
            <button type="button" className="secondary" disabled={current.selected} onClick={() => void onSelect(current.messageId ?? 0, current.id)}><Check size={13} />{current.selected ? '当前版本' : '用这张'}</button>
            {onReroll && <button type="button" className="secondary" onClick={() => void onReroll(current.messageId ?? 0, current.id)}><RotateCcw size={13} />重画</button>}
            {current.messageId != null && <button type="button" className="secondary" onClick={() => { onClose(); onJumpToMessage(current.messageId!); }}>定位楼层</button>}
            <button type="button" className="secondary danger" onClick={() => void removeCurrent()}><Trash2 size={13} />删除</button>
          </div>
        )}
        {current && (
          <dl className="drawer-specs">
            <dt>楼层</dt><dd>{current.floor ?? current.messageId ?? '未记录'}</dd>
            <dt>提示词</dt><dd>{current.prompt || '（无）'}</dd>
            <dt>负面提示词</dt><dd>{current.negative || '（无）'}</dd>
            <dt>模型 / 种子</dt><dd>{current.model || '未知'} · {current.seed ?? '随机'}</dd>
          </dl>
        )}
        {ordered.length > 0 && (
          <div className="drawer-grid">
            {ordered.map((record) => (
              <button key={record.id} className={`drawer-thumb ${record.id === current?.id ? 'selected' : ''}`} title={`第 ${record.floor ?? '?'} 楼`} onClick={() => setActive(record.id)}>
                {images[record.id] ? <img src={images[record.id]} alt={record.prompt.slice(0, 40)} loading="lazy" /> : <LoaderCircle size={14} className="spin" />}
              </button>
            ))}
          </div>
        )}
      </aside>
    </div>
  );
}
