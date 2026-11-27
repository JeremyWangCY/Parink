import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import { Check, ChevronLeft, ChevronRight, Dices, Download, GitBranch, Globe, ImagePlus, Images, Info, LoaderCircle, MoreHorizontal, Pencil, PenLine, RotateCcw, Search, Send, Square, Trash2, Volume2, X } from './icons';
import type { AcuDiceSuggestion, CharacterCard, ChatSummary, FrameContext, GenerationEvent, Illustration, Message, ModelProfile, PluginContributionBundle, PluginSlotAction } from '../types';
import { api } from '../lib/api';
import { loadIllustrationData } from '../lib/illustrationCache';
import { shouldAutoScroll, swipeCount } from '../lib/generation';
import { evaluateSwipeGesture } from '../lib/swipeGuard';
import { weaveAnchoredIllustrations } from '../lib/illustrator';
import { displayText, splitDisplaySegments } from '../lib/regex';
import { snippetAround } from '../lib/search';
import { shouldShowWebSearchEntry } from '../lib/webSearch';
import { parseReplyTags } from '../lib/tags';
import { MessageContent } from './MessageContent';
import { stopAllFrameAudio } from './CardFrame';
import { ScriptOverlay, type ScriptButtonItem, type ScriptOverlayHandle } from './ScriptOverlay';
import { useConfirm } from './ConfirmDialog';
import { useMobile } from '../lib/useMobile';
import { uia, UIA_IDS } from '../lib/uia';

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
    if (hit < 0) { parts.push(slice.slice(cursor)); break; }
    if (hit > cursor) parts.push(slice.slice(cursor, hit));
    parts.push(<mark key={key++}>{slice.slice(hit, hit + q.length)}</mark>);
    cursor = hit + q.length;
  }
  return <>{parts}</>;
}

interface Props {
  chat: ChatSummary | null;
  card: CharacterCard | null;
  messages: Message[];
  profiles: ModelProfile[];
  profileId: string;
  onProfileChange: (id: string) => void;
  generation: GenerationEvent | null;
  busy: boolean;
  regeneratingId: number | null;
  onSend: (text: string) => Promise<void>;
  onStop: () => Promise<void>;
  onRegenerate: (messageId: number) => Promise<void>;
  onSwipe: (messageId: number, index: number) => Promise<void>;
  onLoadOlder: () => Promise<void>;
  onFork: () => Promise<void>;
  onExport: () => Promise<void>;
  onExportNovel: () => Promise<void>;
  onOpenSettings: () => void;
  settingsOpen: boolean;
  onSearch: (query: string) => Promise<Message[]>;
  onOpenWorkbench: () => void;
  onOpenStory: () => void;
  onOpenDice: () => void;
  onReview: (messageId: number) => void;
  onDebug?: (messageId: number) => void;
  onEditMessage: (messageId: number, content: string) => Promise<void>;
  onEditMessageAndRecompute?: (messageId: number, content: string) => Promise<void>;
  onDeleteAfter: (seq: number) => Promise<void>;
  onForkFrom: (seq: number) => Promise<void>;
  onLoadOlderUpTo: (seq: number) => Promise<void>;
  memoryOptions: string[];
  illustrations: Illustration[];
  onIllustrate: (messageId: number) => Promise<void>;
  onRedrawIllustration?: (messageId: number, id: string, prompt: string) => Promise<void>;
  onRerollIllustration?: (messageId: number, id: string) => Promise<void>;
  onDeleteIllustration: (messageId: number, id: string) => Promise<void>;
  onSelectIllustration: (messageId: number, id: string) => Promise<void>;
  pluginDraft: { id: number; text: string } | null;
  onPluginDraftConsumed: () => void;
  externalDiceOutcome?: { id: number; text: string } | null;
  onExternalDiceOutcomeConsumed?: () => void;
  reading: { fontSize: number; lineHeight: number; serif?: boolean; layout?: 'bubble' | 'novel' | 'vn' };
  onReadingChange: (next: { fontSize: number; lineHeight: number; serif?: boolean; layout?: 'bubble' | 'novel' | 'vn' }) => void;
  onOpenPlugins?: () => void;
  bookmarkedIds?: Set<number>;
  onToggleBookmark?: (message: Message) => void;
  onInspectTurn?: () => void;
  immersed: boolean;
  onToggleImmersed: () => void;
  galleryOpen: boolean;
  onGalleryClose: () => void;
  searchOpen: boolean;
  onSearchClose: () => void;
  frameContext?: FrameContext | null;
  scriptOverlayVisible?: boolean;
  onFrameSend?: (text: string, trigger: boolean) => void;
  onFrameInput?: (text: string) => void;
  onFrameTrigger?: () => void;
  onFrameSetMessage?: (index: number, text?: string, swipe?: number) => void;
  onFrameMutated?: () => void;
  notify?: (message: string) => void;
}

function IllustrationStrip({ chatId, records, busy, onRegenerate, onRedraw, onReroll, onDelete, onSelect }: {
  chatId: string; records: Illustration[]; busy: boolean;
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
    if (current) void loadIllustrationData(chatId, current.id).then((data) => { if (active) setSrc(data); }).catch(() => undefined);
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
    try { await onDelete(current.id); } finally { setDeleting(false); }
  };
  return <div className="message-illustrations">
    <div className="illustration-stage">
      {ordered.length > 1 && <button className="illustration-nav" disabled={busy || index <= 0} onClick={() => void move(index - 1)} aria-label="上一张"><ChevronLeft size={16} /></button>}
      <button className={`illustration-main ${params ? 'open' : ''}`} onClick={() => setParams((value) => !value)} title="查看插图参数">
        {src ? <img src={src} alt={current.prompt.slice(0, 80)} loading="lazy" /> : <span className="illustration-loading"><LoaderCircle size={16} className="spin" /></span>}
      </button>
      {ordered.length > 1 && <button className="illustration-nav" disabled={busy || index >= ordered.length - 1} onClick={() => void move(index + 1)} aria-label="下一张"><ChevronRight size={16} /></button>}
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
    {params && <dl className="illustration-params">
      <dt>提示词</dt><dd>{current.prompt || '（无）'}</dd>
      <dt>负面</dt><dd>{current.negative || '（无）'}</dd>
      <dt>模型 / 种子</dt><dd>{current.model || '未知'} · {current.seed ?? '随机'}</dd>
      <dt>楼层 / 槽位</dt><dd>#{current.floor ?? '—'} · {current.slot} · {current.slotId}</dd>
    </dl>}
  </div>;
}

function IllustrationDrawer({ open, chatId, records, onClose, onSelect, onReroll, onDelete, onJumpToMessage }: {
  open: boolean; chatId: string; records: Illustration[]; onClose: () => void;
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
  return <div className="drawer-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
    <aside className="illustration-drawer" {...uia(UIA_IDS.chat.galleryDrawer, '插图库')}>
      <header><div><h2>本对话插图库</h2><p>{ordered.length} 张</p></div><button className="icon-button" title="关闭插图库" onClick={onClose}><X size={17} /></button></header>
      {current ? <div className="drawer-preview">{src ? <img src={src} alt={current.prompt.slice(0, 80)} /> : <span className="drawer-loading"><LoaderCircle size={18} className="spin" />正在读取插图</span>}</div> : <div className="drawer-empty"><Images size={28} /><strong>暂无插图</strong><span>可在楼层操作点击「配图」，或启用插图插件自动生成。</span></div>}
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
      {current && <dl className="drawer-specs">
        <dt>楼层</dt><dd>{current.floor ?? current.messageId ?? '未记录'}</dd>
        <dt>提示词</dt><dd>{current.prompt || '（无）'}</dd>
        <dt>负面提示词</dt><dd>{current.negative || '（无）'}</dd>
        <dt>模型 / 种子</dt><dd>{current.model || '未知'} · {current.seed ?? '随机'}</dd>
      </dl>}
      {ordered.length > 0 && <div className="drawer-grid">{ordered.map((record) => <button key={record.id} className={`drawer-thumb ${record.id === current?.id ? 'selected' : ''}`} title={`第 ${record.floor ?? '?'} 楼`} onClick={() => setActive(record.id)}>
        {images[record.id] ? <img src={images[record.id]} alt={record.prompt.slice(0, 40)} loading="lazy" /> : <LoaderCircle size={14} className="spin" />}
      </button>)}</div>}
    </aside>
  </div>;
}

export function ChatView(props: Props) {
  const isMobile = useMobile();
  const [draft, setDraft] = useState('');
  const composerRef = useRef<HTMLTextAreaElement>(null);
  useEffect(() => {
    if (!props.pluginDraft) return;
    setDraft(props.pluginDraft.text);
    props.onPluginDraftConsumed();
    requestAnimationFrame(() => composerRef.current?.focus());
  }, [props.pluginDraft]);
  useEffect(() => {
    if (!props.externalDiceOutcome) return;
    setPendingDiceOutcome(props.externalDiceOutcome.text);
    setSelectedSuggestionIdx(null);
    props.onExternalDiceOutcomeConsumed?.();
  }, [props.externalDiceOutcome]);
  const [query, setQuery] = useState('');
  const [results, setResults] = useState<Message[]>([]);
  const [illustratingId, setIllustratingId] = useState<number | null>(null);
  const [speakingId, setSpeakingId] = useState<number | null>(null);
  const [editingId, setEditingId] = useState<number | null>(null);
  const [editDraft, setEditDraft] = useState('');
  const [toolsDrawerOpen, setToolsDrawerOpen] = useState(false);
  const [sendMenuOpen, setSendMenuOpen] = useState(false);
  const [helpingWrite, setHelpingWrite] = useState(false);
  const sendLongPressRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [pluginContribs, setPluginContribs] = useState<PluginContributionBundle[]>([]);
  useEffect(() => {
    if (typeof api.listPluginContributions !== 'function') return;
    let alive = true;
    void api.listPluginContributions()
      .then((list) => { if (alive) setPluginContribs(Array.isArray(list) ? list : []); })
      .catch(() => { if (alive) setPluginContribs([]); });
    return () => { alive = false; };
  }, [props.chat?.id]);
  const [recomputingId, setRecomputingId] = useState<number | null>(null);
  const [speechError, setSpeechError] = useState('');
  const [webSearchEnabled, setWebSearchEnabled] = useState(false);
  const [actionsMenuId, setActionsMenuId] = useState<number | null>(null);
  const [diceSuggestions, setDiceSuggestions] = useState<AcuDiceSuggestion[]>([]);
  const [rollingSuggestionIdx, setRollingSuggestionIdx] = useState<number | null>(null);
  const [selectedSuggestionIdx, setSelectedSuggestionIdx] = useState<number | null>(null);
  const [pendingDiceOutcome, setPendingDiceOutcome] = useState('');
  const [showDiceOutcome, setShowDiceOutcome] = useState(true);
  useEffect(() => {
    let alive = true;
    if (typeof api.settingsBundle === 'function') {
      void api.settingsBundle()
        .then((s) => { if (alive) setShowDiceOutcome(s?.show_dice_outcome !== 'false'); })
        .catch(() => undefined);
    }
    const onSettingChanged = (event: Event) => {
      const detail = (event as CustomEvent<{ key?: string; value?: string | null }>).detail;
      if (detail?.key === 'show_dice_outcome') {
        setShowDiceOutcome(detail.value !== 'false');
      }
    };
    window.addEventListener('gorp:setting-changed', onSettingChanged);
    return () => {
      alive = false;
      window.removeEventListener('gorp:setting-changed', onSettingChanged);
    };
  }, []);
  useEffect(() => {
    if (!props.chat?.id || props.busy || typeof api.acuDiceState !== 'function') {
      if (!props.chat?.id) {
        setDiceSuggestions([]);
        setPendingDiceOutcome('');
        setSelectedSuggestionIdx(null);
      }
      return;
    }
    let alive = true;
    void api.acuDiceState(props.chat.id)
      .then((state) => { if (alive) setDiceSuggestions(state?.suggestions ?? []); })
      .catch(() => { if (alive) setDiceSuggestions([]); });
    return () => { alive = false; };
  }, [props.chat?.id, props.messages.length, props.busy]);
  // 楼层显示渲染：后端用同一套 EJS（runType=render，最近 20 楼）算出要覆盖的正文。
  const [renderedFloors, setRenderedFloors] = useState<Record<string, string>>({});
  const [scriptButtons, setScriptButtons] = useState<ScriptButtonItem[]>([]);
  const scriptOverlayRef = useRef<ScriptOverlayHandle | null>(null);
  const wasBusyRef = useRef(false);
  const speechAudio = useRef<HTMLAudioElement | null>(null);
  const actionsMenuRef = useRef<HTMLDivElement>(null);
  const scroll = useRef<HTMLDivElement>(null);
  const stick = useRef(true);
  useEffect(() => {
    setScriptButtons([]);
    return () => stopAllFrameAudio();
  }, [props.chat?.id]);
  useEffect(() => {
    if (!props.frameContext?.scripts.length) {
      wasBusyRef.current = props.busy;
      return;
    }
    if (props.busy && !wasBusyRef.current) {
      scriptOverlayRef.current?.emitEvent('generation_started');
    } else if (!props.busy && wasBusyRef.current) {
      const lastIndex = Math.max(0, props.messages.length - 1);
      scriptOverlayRef.current?.emitEvent('message_received', lastIndex);
      scriptOverlayRef.current?.emitEvent('character_message_rendered', lastIndex);
      scriptOverlayRef.current?.emitEvent('generation_ended', lastIndex);
    }
    wasBusyRef.current = props.busy;
  }, [props.busy, props.messages.length, props.frameContext?.scripts.length]);
  useEffect(() => {
    if (stick.current) scroll.current?.scrollTo({ top: scroll.current.scrollHeight, behavior: props.generation?.phase === 'running' ? 'instant' : 'smooth' });
  }, [props.messages.length, props.generation?.text, props.generation?.phase]);
  // 打开对话 / 首屏楼层到位时强制落到底部。旧的 stick 判断会被「楼层还没渲染完」时的高度抖动
  // 打成 false，于是停在列表上方的空白处（2026-11-20 实测：必须手动滚轮才看到正文）。
  const pinnedChat = useRef<string | null>(null);
  useLayoutEffect(() => {
    const el = scroll.current;
    if (!el || !props.chat || props.messages.length === 0) return;
    if (pinnedChat.current === props.chat.id) return;
    pinnedChat.current = props.chat.id;
    stick.current = true;
    const jump = () => { el.scrollTo({ top: el.scrollHeight, behavior: 'instant' }); };
    jump();
    // 测试用的迷你 DOM 没有 rAF/cAF，兼容一下就跳过二次校正。
    if (typeof requestAnimationFrame !== 'function') return;
    const first = requestAnimationFrame(() => { jump(); requestAnimationFrame(jump); });
    return () => { if (typeof cancelAnimationFrame === 'function') cancelAnimationFrame(first); };
  }, [props.chat?.id, props.messages.length]);
  // 楼层里的图片 / 脚本层 iframe 会在之后才把高度撑开，撑开时若仍贴着底部就继续贴住。
  useEffect(() => {
    const el = scroll.current;
    if (!el || typeof ResizeObserver === 'undefined') return;
    const keep = () => { if (stick.current) el.scrollTop = el.scrollHeight; };
    const observer = new ResizeObserver(keep);
    observer.observe(el);
    Array.from(el.children).forEach((child) => observer.observe(child));
    return () => observer.disconnect();
  }, [props.chat?.id, props.messages.length]);
  useEffect(() => { setDraft(''); props.onSearchClose(); setEditingId(null); setActionsMenuId(null); stick.current = true; }, [props.chat?.id]);
  const topSentinelRef = useRef<HTMLDivElement | null>(null);
  const loadingOlderRef = useRef(false);
  const [loadingOlder, setLoadingOlder] = useState(false);
  const lastVerticalScrollAtRef = useRef(0);
  const touchStartRef = useRef<{ x: number; y: number; messageId: number } | null>(null);

  const canLoadOlder = props.messages.length > 0 && (props.messages[0]?.seq ?? 0) > 0;

  const loadOlderWithAnchor = useCallback(async () => {
    if (!canLoadOlder || loadingOlderRef.current) return;
    const el = scroll.current;
    // Chromium already anchors the visible floor when older DOM nodes are prepended.
    const needsManualAnchor = !globalThis.CSS?.supports('overflow-anchor', 'auto');
    const prevHeight = el?.scrollHeight ?? 0;
    const prevTop = el?.scrollTop ?? 0;
    loadingOlderRef.current = true;
    setLoadingOlder(true);
    try {
      await props.onLoadOlder();
      if (el && needsManualAnchor && typeof requestAnimationFrame === 'function') {
        requestAnimationFrame(() => {
          const delta = el.scrollHeight - prevHeight;
          if (delta > 0) el.scrollTo({ top: prevTop + delta, behavior: 'instant' });
        });
      }
    } finally {
      loadingOlderRef.current = false;
      setLoadingOlder(false);
    }
  }, [canLoadOlder, props.onLoadOlder]);

  // 顶滚无感自动加载历史楼层：距顶部 ~400px 时自动静默加载上一批并锁定滚动锚点防跳动。
  useEffect(() => {
    const sentinel = topSentinelRef.current;
    const rootEl = scroll.current;
    if (!sentinel || !rootEl || !canLoadOlder || typeof IntersectionObserver === 'undefined') return;
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries.some((entry) => entry.isIntersecting)) {
          void loadOlderWithAnchor();
        }
      },
      { root: rootEl, rootMargin: '400px 0px 0px 0px' },
    );
    observer.observe(sentinel);
    return () => observer.disconnect();
  }, [canLoadOlder, loadOlderWithAnchor, props.chat?.id]);

  // 可见楼层里带模板或渲染钩子的才要跑沙箱；设置中心打开期间暂缓重算，关闭时统一刷新一次。
  const floorSignature = props.messages.map((message) => `${message.id}:${message.swipeId}`).join(',');
  useEffect(() => {
    if (!props.chat || props.settingsOpen) return;
    const ids = props.messages.map((message) => message.id).filter((id) => id > 0);
    if (ids.length === 0) { setRenderedFloors({}); return; }
    let alive = true;
    api.renderFloors(props.chat.id, ids)
      .then((result) => { if (alive) setRenderedFloors(result); })
      .catch(() => { if (alive) setRenderedFloors({}); });
    return () => { alive = false; };
  }, [props.chat?.id, floorSignature, props.card?.name, props.settingsOpen]);
  useEffect(() => {
    if (actionsMenuId === null) return;
    const onPointer = (event: MouseEvent) => {
      if (actionsMenuRef.current && !actionsMenuRef.current.contains(event.target as Node)) setActionsMenuId(null);
    };
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        event.stopPropagation();
        setActionsMenuId(null);
      }
    };
    document.addEventListener('mousedown', onPointer);
    window.addEventListener('keydown', onKey, true);
    return () => {
      document.removeEventListener('mousedown', onPointer);
      window.removeEventListener('keydown', onKey, true);
    };
  }, [actionsMenuId]);
  // 联网入口只在 web-search 插件启用时出现；拉取失败或禁用时一律不渲染。
  // 设置中心关闭后重新拉一次，插件刚被启用/禁用时输入框入口立即跟随，无需切换对话或重启。
  useEffect(() => {
    if (props.settingsOpen) return;
    let alive = true;
    api.webSearchConfig()
      .then((config) => { if (alive) setWebSearchEnabled(config.enabled); })
      .catch(() => { if (alive) setWebSearchEnabled(false); });
    return () => { alive = false; };
  }, [props.chat?.id, props.settingsOpen]);
  const illustrationsByMsg = useMemo(() => {
    const map = new Map<number, Illustration[]>();
    for (const record of props.illustrations) {
      if (record.messageId == null) continue;
      const list = map.get(record.messageId);
      if (list) list.push(record);
      else map.set(record.messageId, [record]);
    }
    return map;
  }, [props.illustrations]);
  const { stripByMsg, inlineByMsg } = useMemo(() => {
    const strip = new Map<number, Illustration[]>();
    const inline = new Map<number, Illustration[]>();
    const maxSeq = props.messages.at(-1)?.seq ?? 0;
    for (const message of props.messages) {
      if (message.role !== 'assistant') continue;
      const floorIllustrations = illustrationsByMsg.get(message.id) ?? [];
      if (floorIllustrations.length === 0) continue;
      const inlineCandidates = floorIllustrations.filter(
        (record) => record.selected && ((record.anchor && record.anchor.trim().length >= 4) || record.block !== null),
      );
      inline.set(message.id, inlineCandidates);
      const inlineIds = new Set<string>();
      if (inlineCandidates.length > 0) {
        const depth = Math.max(0, maxSeq - message.seq);
        const bodySource = parseReplyTags(
          displayText(
            props.card,
            renderedFloors[String(message.id)] ?? message.content,
            2,
            depth,
            undefined,
            props.frameContext?.displayRegexScripts ?? null,
          ),
        ).content;
        const segments = splitDisplaySegments(bodySource);
        if (!segments.some((s) => s.kind === 'html') &&
            !/<(?:div|span|p|table|details|summary|section|article|ul|ol|li|h[1-6]|blockquote|code|pre|img|svg)\b/i.test(bodySource)) {
          const { pieces } = weaveAnchoredIllustrations(bodySource, inlineCandidates);
          for (const p of pieces) {
            if (p.kind === 'image') inlineIds.add(p.record.id);
          }
        }
      }
      strip.set(message.id, floorIllustrations.filter((record) => !inlineIds.has(record.id)));
    }
    return { stripByMsg: strip, inlineByMsg: inline };
  }, [props.messages, props.card, props.frameContext?.displayRegexScripts, renderedFloors, illustrationsByMsg]);
  if (!props.chat || !props.card) return <main className="chat-empty" {...uia(UIA_IDS.chat.empty, '空对话状态')}><div className="empty-orbit">G</div><h1>选择一个对话</h1></main>;
  const submit = () => {
    const text = draft.trim();
    if (!text || props.busy) return;
    const payload = pendingDiceOutcome ? `${text}\n\n${pendingDiceOutcome}` : text;
    setDraft('');
    setPendingDiceOutcome('');
    setSelectedSuggestionIdx(null);
    void props.onSend(payload).catch(() => undefined);
  };
  const runSearch = async () => { if (query.trim()) setResults(await props.onSearch(query.trim())); };
  const lastAssistant = [...props.messages].reverse().find((message) => message.role === 'assistant');
  const lastAssistantId = lastAssistant?.id;
  const parsedOptions = lastAssistant ? parseReplyTags(lastAssistant.content).options : [];
  const suggestionLabels = new Set(diceSuggestions.map((s) => s.label.trim()));
  const chipOptions = [...new Set([...parsedOptions, ...props.memoryOptions])]
    .filter((opt) => opt && !suggestionLabels.has(opt.trim()))
    .slice(0, 6);
  const fillDraft = (text: string) => { setDraft(text); composerRef.current?.focus(); };
  const pickSuggestion = async (item: AcuDiceSuggestion, index: number) => {
    const cmd = item.command?.trim() ?? '';
    const skipRoll = !cmd || cmd === '无' || item.fixed === '无' || typeof api.acuDiceCall !== 'function' || Boolean(item.error);
    setSelectedSuggestionIdx(index);
    fillDraft(item.label);
    if (skipRoll) {
      setPendingDiceOutcome('');
      return;
    }
    setRollingSuggestionIdx(index);
    try {
      const result = String((await api.acuDiceCall(props.chat!.id, 'runCommand', { command: cmd })) ?? '').trim();
      setPendingDiceOutcome(result);
    } catch {
      setPendingDiceOutcome('');
    } finally {
      setRollingSuggestionIdx(null);
    }
  };
  const lastMessageId = props.messages.at(-1)?.id;
  const startEdit = (message: Message) => { setEditingId(message.id); setEditDraft(message.content); };
  const saveEdit = async (message: Message) => {
    const text = editDraft.trim();
    if (!text) return;
    await props.onEditMessage(message.id, text);
    setEditingId(null);
  };
  const saveEditAndRecompute = async (message: Message) => {
    const text = editDraft.trim();
    if (!text || !props.onEditMessageAndRecompute) return;
    setRecomputingId(message.id);
    try {
      await props.onEditMessageAndRecompute(message.id, text);
      setEditingId(null);
    } finally {
      setRecomputingId(null);
    }
  };
  const jumpTo = async (message: Message) => {
    let el = document.getElementById(`message-${message.id}`);
    if (!el) {
      await props.onLoadOlderUpTo(message.seq);
      requestAnimationFrame(() => {
        document.getElementById(`message-${message.id}`)?.scrollIntoView({ behavior: 'smooth', block: 'center' });
      });
      return;
    }
    el.scrollIntoView({ behavior: 'smooth', block: 'center' });
  };
  const speak = async (message: Message) => {
    if (speakingId === message.id) {
      speechAudio.current?.pause();
      setSpeakingId(null);
      return;
    }
    setSpeakingId(message.id); setSpeechError('');
    try {
      const reply = await api.speakText(message.content);
      speechAudio.current?.pause();
      const audio = new Audio(reply.audio);
      speechAudio.current = audio;
      audio.onended = () => setSpeakingId(null);
      audio.onerror = () => { setSpeechError('音频播放失败'); setSpeakingId(null); };
      await audio.play();
    } catch (reason) { setSpeechError(String(reason)); setSpeakingId(null); }
  };
  const applyPluginEffect = (effect: { type?: string; insert?: string; copy?: string; toast?: string; open?: string; command?: string; text?: string; target?: string } | null | undefined, pluginName: string) => {
    if (!effect || typeof effect !== 'object') return;
    if (effect.type === 'insert' && effect.text) { fillDraft(effect.text); return; }
    if (effect.type === 'copy' && effect.text) { void navigator.clipboard?.writeText(effect.text); props.notify?.(`${pluginName}：已复制`); return; }
    if (effect.type === 'toast' && effect.text) { props.notify?.(`${pluginName}：${effect.text}`); return; }
    if (effect.type === 'open') { props.onOpenPlugins?.(); return; }
    if (effect.type === 'command' && effect.command) { void props.onSend(`/${effect.command.replace(/^\/+/, '')}`); return; }
    if (typeof effect.insert === 'string' && effect.insert) fillDraft(effect.insert);
    if (typeof effect.copy === 'string' && effect.copy) void navigator.clipboard?.writeText(effect.copy);
    if (typeof effect.toast === 'string' && effect.toast) props.notify?.(`${pluginName}：${effect.toast}`);
    if (typeof effect.open === 'string' && effect.open) props.onOpenPlugins?.();
    if (typeof effect.command === 'string' && effect.command) void props.onSend(`/${effect.command.replace(/^\/+/, '')}`);
  };

  const triggerPluginAction = async (
    bundle: PluginContributionBundle,
    action: PluginSlotAction,
    surface: 'composer' | 'message',
    message?: Message,
  ) => {
    if (action.panel) {
      props.onOpenPlugins?.();
      return;
    }
    if (action.effect) {
      applyPluginEffect(action.effect, bundle.pluginName);
      return;
    }
    if (typeof api.runPluginAction !== 'function') return;
    try {
      const res = await api.runPluginAction({
        pluginId: bundle.pluginId,
        actionId: action.id,
        surface,
        chatId: props.chat?.id ?? null,
        message: message ? { id: message.id, seq: message.seq, role: message.role, content: message.content } : null,
        draft: surface === 'composer' ? draft : null,
        profileId: props.profileId || undefined,
      });
      if (typeof res === 'string' && res.trim()) {
        props.notify?.(`${bundle.pluginName}：${res}`);
      } else if (res && typeof res === 'object') {
        applyPluginEffect(res as Record<string, string>, bundle.pluginName);
      }
    } catch (err) {
      props.notify?.(`${bundle.pluginName} 出错：${String(err)}`);
    }
  };

  const helpWrite = async () => {
    if (!props.chat || !props.profileId || helpingWrite || props.busy) return;
    setHelpingWrite(true);
    setToolsDrawerOpen(false);
    try {
      const suggestion = await api.planTurn(
        props.chat.id,
        props.profileId,
        '请以玩家视角替我起草一句简短自然、可直接发送的行动或对白（1-2句，不要加解释和引号）',
      );
      const cleaned = suggestion.trim().replace(/^["「『]+|["」』]+$/g, '');
      if (cleaned) fillDraft(cleaned);
    } catch (err) {
      props.notify?.(`帮我写失败：${String(err)}`);
    } finally {
      setHelpingWrite(false);
    }
  };

  const layoutClass = props.reading.layout === 'novel'
    ? ' chat-layout-novel'
    : props.reading.layout === 'vn'
      ? ' chat-layout-vn'
      : '';
  const streamingNew = props.generation && !props.regeneratingId && ['running', 'error', 'cancelled'].includes(props.generation.phase) && props.generation.text;
  return <main className={`chat-workspace${layoutClass}`} {...uia(UIA_IDS.chat.root, '对话工作区')} style={{
    '--reading-font-size': `${props.reading.fontSize}px`,
    '--reading-line-height': String(props.reading.lineHeight),
    '--reading-font-family': props.reading.serif ? '"Noto Serif SC", "Source Han Serif SC", "Songti SC", SimSun, serif' : 'var(--font-ui)',
  } as CSSProperties}>
    {props.searchOpen && <div className="floor-search" {...uia(UIA_IDS.chat.search, '楼层搜索')}><Search size={16} /><input autoFocus value={query} onChange={(event) => setQuery(event.target.value)} onKeyDown={(event) => { if (event.key === 'Enter') void runSearch(); }} placeholder="搜索完整对话正文" /><button className="secondary" onClick={() => void runSearch()}>搜索</button><button className="icon-button" onClick={props.onSearchClose} aria-label="关闭搜索"><X size={16} /></button>
      {results.length > 0 && <div className="search-results">{results.map((message) => <button key={message.id} onClick={() => void jumpTo(message)}><span>#{message.seq} · {message.role}</span><p><Highlighted text={message.content} query={query} /></p></button>)}</div>}
    </div>}
    <div className="messages" {...uia(UIA_IDS.chat.messages, '消息列表')} ref={scroll} onScroll={(event) => { const target = event.currentTarget; lastVerticalScrollAtRef.current = Date.now(); stick.current = shouldAutoScroll(target.scrollHeight - target.scrollTop - target.clientHeight); }}>
      <div ref={topSentinelRef} className="history-sentinel" aria-hidden="true" />
      <div className="history-actions"><button className="text-button" {...uia(UIA_IDS.chat.loadOlder, '加载更早楼层')} onClick={() => void loadOlderWithAnchor()} disabled={!canLoadOlder || loadingOlder}><span>{loadingOlder ? '加载中…' : '加载更早楼层'}</span></button><span>界面分页读取 · 提示词仍使用完整历史</span></div>
      {props.messages.map((message, messageIndex) => {
        const versions = swipeCount(message.swipes);
        const replaced = props.regeneratingId === message.id && props.generation?.text;
        const content = replaced ? props.generation!.text : message.content;
        const floorIllustrations = message.role === 'assistant' ? (illustrationsByMsg.get(message.id) ?? []) : [];
        const inlineCandidates = message.role === 'assistant' ? (inlineByMsg.get(message.id) ?? []) : [];
        const stripRecords = replaced ? floorIllustrations : (stripByMsg.get(message.id) ?? []);
        const canSwipeGesture = isMobile && (versions > 1 || (message.role === 'assistant' && message.id === lastAssistantId)) && !props.busy && editingId !== message.id;
        return <article
          id={`message-${message.id}`}
          key={message.id}
          className={`message ${message.role}`}
          onTouchStart={canSwipeGesture ? (ev) => {
            const t = ev.touches[0];
            if (t) touchStartRef.current = { x: t.clientX, y: t.clientY, messageId: message.id };
          } : undefined}
          onTouchEnd={canSwipeGesture ? (ev) => {
            const start = touchStartRef.current;
            touchStartRef.current = null;
            const t = ev.changedTouches[0];
            if (!start || !t || start.messageId !== message.id) return;
            const dir = evaluateSwipeGesture({
              dx: t.clientX - start.x,
              dy: t.clientY - start.y,
              msSinceVerticalScroll: Date.now() - lastVerticalScrollAtRef.current,
            });
            if (dir === 'left') {
              if (message.swipeId < versions - 1) {
                void props.onSwipe(message.id, message.swipeId + 1);
              } else if (message.role === 'assistant' && message.id === lastAssistantId) {
                void props.onRegenerate(message.id);
              }
            } else if (dir === 'right' && message.swipeId > 0) {
              void props.onSwipe(message.id, message.swipeId - 1);
            }
          } : undefined}
        >
          <div className="message-meta"><span className={`role-dot ${message.role}`} /><strong>{message.role === 'user' ? '你' : message.role === 'opening' ? '开场' : props.card!.name}</strong><span>#{message.seq}</span><time>{new Date(message.createdAt).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })}</time></div>
          {editingId === message.id && (
            <div className="message-editor">
              <textarea autoFocus rows={6} value={editDraft} onChange={(event) => setEditDraft(event.target.value)} spellCheck={false} />
              <div className="message-editor-actions">
                <button className="text-button" disabled={!editDraft.trim() || recomputingId !== null} onClick={() => void saveEdit(message)}><Check size={13} />保存</button>
                {props.onEditMessageAndRecompute && message.role === 'assistant' && message.id === lastMessageId && (
                  <button
                    className="text-button"
                    disabled={!editDraft.trim() || recomputingId !== null}
                    title="重算最后一楼的变量与记录表（先清掉旧快照再算，避免累加）"
                    onClick={() => void saveEditAndRecompute(message)}
                  >
                    {recomputingId === message.id ? '重算中…' : '保存并重算状态'}
                  </button>
                )}
                <button className="text-button" disabled={recomputingId !== null} onClick={() => setEditingId(null)}>取消</button>
              </div>
            </div>
          )}
          <div className="message-content-wrap" hidden={editingId === message.id}>
            <MessageContent
                card={props.card}
                message={message}
                maxSeq={props.messages.at(-1)?.seq ?? message.seq}
                content={content}
                rendered={renderedFloors[String(message.id)]}
                displayRegexScripts={props.frameContext?.displayRegexScripts ?? null}
                chatId={props.chat!.id}
                profileId={props.profileId}
                frameData={props.frameContext?.data ?? null}
                messageIndex={messageIndex >= 0 ? messageIndex : message.seq}
                onFrameSend={props.onFrameSend}
                onFrameInput={props.onFrameInput ?? ((text) => fillDraft(text))}
                onFrameTrigger={props.onFrameTrigger}
                onFrameSetMessage={props.onFrameSetMessage}
                onFrameMutated={props.onFrameMutated}
                notify={props.notify}
                illustrations={inlineCandidates}
                busy={props.busy}
                onRedrawIllustration={props.onRedrawIllustration ? (id, promptText) => props.onRedrawIllustration!(message.id, id, promptText) : undefined}
                onRerollIllustration={props.onRerollIllustration ? (id) => props.onRerollIllustration!(message.id, id) : undefined}
                onDeleteIllustration={(id) => props.onDeleteIllustration(message.id, id)}
              />
          </div>
          {message.role === 'assistant' && stripRecords.length > 0 && (
            <IllustrationStrip
              chatId={props.chat!.id}
              records={stripRecords}
              busy={props.busy}
              onRegenerate={() => props.onIllustrate(message.id)}
              onRedraw={props.onRedrawIllustration ? (id, promptText) => props.onRedrawIllustration!(message.id, id, promptText) : undefined}
              onReroll={props.onRerollIllustration ? (id) => props.onRerollIllustration!(message.id, id) : undefined}
              onDelete={(id) => props.onDeleteIllustration(message.id, id)}
              onSelect={(id) => props.onSelectIllustration(message.id, id)}
            />
          )}
          <div className="message-actions">
            {versions > 1 && <div className="swipe-control"><button disabled={message.swipeId <= 0 || props.busy} onClick={() => void props.onSwipe(message.id, message.swipeId - 1)}><ChevronLeft size={14} /></button><span>{message.swipeId + 1} / {versions}</span><button disabled={message.swipeId >= versions - 1 || props.busy} onClick={() => void props.onSwipe(message.id, message.swipeId + 1)}><ChevronRight size={14} /></button></div>}
            {message.role === 'assistant' && message.id === lastAssistantId && <button className="text-button" disabled={props.busy} onClick={() => void props.onRegenerate(message.id)}><RotateCcw size={13} />重新生成</button>}
            {message.role === 'assistant' && <button className="text-button" disabled={props.busy || illustratingId === message.id} onClick={async () => {
              setIllustratingId(message.id);
              try { await props.onIllustrate(message.id); } finally { setIllustratingId(null); }
            }}>{illustratingId === message.id ? <LoaderCircle size={13} className="spin" /> : <ImagePlus size={13} />}{props.illustrations.some((record) => record.messageId === message.id) ? '重画' : '配图'}</button>}
            <div className="actions-menu" ref={actionsMenuId === message.id ? actionsMenuRef : undefined}>
              <button className="icon-button" aria-label="更多操作" onClick={() => setActionsMenuId(actionsMenuId === message.id ? null : message.id)}><MoreHorizontal size={14} /></button>
              {actionsMenuId === message.id && (
                <div className="actions-menu-popover">
                  <button className="actions-menu-item" disabled={props.busy} onClick={() => { setActionsMenuId(null); startEdit(message); }}><Pencil size={13} />编辑</button>
                  <button className="actions-menu-item" disabled={props.busy} onClick={() => { setActionsMenuId(null); void props.onForkFrom(message.seq); }}><GitBranch size={13} />创建分支</button>
                  {message.role === 'assistant' && <button className="actions-menu-item" disabled={props.busy} onClick={() => { setActionsMenuId(null); props.onReview(message.id); }}><PenLine size={13} />审阅</button>}
                  {props.onDebug && message.role === 'assistant' && <button className="actions-menu-item" disabled={props.busy} onClick={() => { setActionsMenuId(null); props.onDebug!(message.id); }}><Search size={13} />调试</button>}
                  {message.role === 'assistant' && <button className="actions-menu-item" onClick={() => { setActionsMenuId(null); void speak(message); }}><Volume2 size={13} />{speakingId === message.id ? '停止' : '朗读'}</button>}
                  {props.onToggleBookmark && (
                    <button className="actions-menu-item" onClick={() => { setActionsMenuId(null); props.onToggleBookmark!(message); }}>
                      <Check size={13} />{props.bookmarkedIds?.has(message.id) ? '取消书签' : '加书签'}
                    </button>
                  )}
                  {props.onInspectTurn && message.role === 'assistant' && (
                    <button className="actions-menu-item" onClick={() => { setActionsMenuId(null); props.onInspectTurn!(); }}>
                      <Info size={13} />看看发了什么
                    </button>
                  )}
                  {pluginContribs
                    .filter((b) => !b.disabledSlots.includes('messageActions') && b.contributes.messageActions.length > 0)
                    .map((bundle) => (
                      <div key={bundle.pluginId}>
                        <div className="topbar-menu-sep" />
                        <div className="plugin-menu-group-label">{bundle.pluginName}</div>
                        {bundle.contributes.messageActions.map((act) => (
                          <button
                            key={`${bundle.pluginId}:${act.id}`}
                            className="actions-menu-item"
                            disabled={props.busy}
                            onClick={() => { setActionsMenuId(null); void triggerPluginAction(bundle, act, 'message', message); }}
                          >
                            {act.label}
                          </button>
                        ))}
                      </div>
                    ))}
                  <div className="topbar-menu-sep" />
                  <button className="actions-menu-item danger" disabled={props.busy} onClick={() => { setActionsMenuId(null); void props.onDeleteAfter(message.seq); }}><Trash2 size={13} />删除后续</button>
                </div>
              )}
            </div>
          </div>
          {message.role === 'assistant' && pluginContribs.some((b) => !b.disabledSlots.includes('turnNote') && b.contributes.turnNote.length > 0) && (
            <div className="plugin-turn-note">
              {pluginContribs
                .filter((b) => !b.disabledSlots.includes('turnNote'))
                .flatMap((b) => b.contributes.turnNote.map((n) => n.label || b.pluginName))
                .slice(0, 2)
                .join(' · ')}
            </div>
          )}
        </article>;
      })}
      {streamingNew && <article className="message assistant streaming"><div className="message-meta"><span className={`role-dot assistant`} /><strong>{props.card.name}</strong><span>生成中</span></div><MessageContent card={props.card} message={{ id: -1, chatId: props.chat.id, seq: (props.messages.at(-1)?.seq ?? -1) + 1, role: 'assistant', content: props.generation!.text, createdAt: Date.now(), variables: null, swipes: null, swipeId: 0 }} maxSeq={(props.messages.at(-1)?.seq ?? 0) + 1} content={props.generation!.text} streaming /></article>}
      {props.busy && !props.generation?.text && <div className="thinking"><LoaderCircle size={16} className="spin" />正在生成回复…</div>}
    </div>
    <div className="composer-wrap">
      {props.generation?.error && <div className="error-banner composer-error">{props.generation.error}</div>}
      {speechError && <div className="error-banner composer-error">朗读：{speechError}</div>}
      {(() => {
        const gorpSettings = (props.card?.extensions as Record<string, Record<string, unknown>> | undefined)?.gorp_settings;
        const tableOptsOn = gorpSettings?.options !== false;
        const proseOptsOn = gorpSettings?.proseOptions === true;
        const visibleTableOpts = tableOptsOn ? diceSuggestions : [];
        const visibleProseOpts = proseOptsOn && visibleTableOpts.length === 0 ? chipOptions : [];
        if ((visibleTableOpts.length === 0 && visibleProseOpts.length === 0) || props.messages.at(-1)?.role !== 'assistant' || props.busy) return null;
        return (
        <div className="option-chips">
          <span className="option-chips-label">候选行动</span>
          {visibleTableOpts.map((item, index) => {
            const hasRoll = Boolean(item.command?.trim() && item.command.trim() !== '无' && item.fixed !== '无' && !item.error);
            const isHard = /困难|极难|极限/.test(`${item.caption} ${item.command}`);
            const isSelected = selectedSuggestionIdx === index;
            return (
              <button
                key={`sug-${index}-${item.label}`}
                type="button"
                className={`option-chip option-chip-check${hasRoll ? ' has-check' : ''}${isSelected ? ' active' : ''}`}
                disabled={rollingSuggestionIdx !== null}
                onClick={() => void pickSuggestion(item, index)}
              >
                <span className="option-chip-text">{item.label}</span>
                {item.caption && item.caption !== '无' && (
                  <span className={`option-check-badge${isHard ? ' is-hard' : ''}`}>
                    {rollingSuggestionIdx === index ? <LoaderCircle size={11} className="spin" /> : hasRoll ? <Dices size={11} /> : null}
                    {item.caption}
                  </span>
                )}
              </button>
            );
          })}
          {visibleProseOpts.map((option, index) => <button key={`${index}-${option}`} type="button" className="option-chip" onClick={() => { setSelectedSuggestionIdx(null); setPendingDiceOutcome(''); fillDraft(option); }}>{option}</button>)}
        </div>
        );
      })()}
      {scriptButtons.length > 0 && !props.busy && (
        <div className="option-chips script-buttons">
          <span className="option-chips-label">脚本功能</span>
          {scriptButtons.map((btn, index) => (
            <button
              key={`${btn.script}:${btn.name}:${index}`}
              type="button"
              className="option-chip"
              onClick={() => scriptOverlayRef.current?.clickButton(btn.script, btn.name)}
            >
              {btn.name}
            </button>
          ))}
        </div>
      )}
      {(() => {
        const strips = pluginContribs
          .filter((b) => !b.disabledSlots.includes('composerStrip') && b.contributes.composerStrip.length > 0)
          .flatMap((b) => b.contributes.composerStrip.map((s) => ({ bundle: b, strip: s })));
        if (strips.length === 0) return null;
        return (
          <div className="plugin-composer-strip">
            {strips.map(({ bundle, strip }) => (
              <button
                key={`${bundle.pluginId}:${strip.id}`}
                type="button"
                onClick={() => {
                  if (strip.panel) props.onOpenPlugins?.();
                  else void triggerPluginAction(bundle, { id: strip.id, label: strip.text || bundle.pluginName }, 'composer');
                }}
              >
                {strip.text || bundle.pluginName}
              </button>
            ))}
          </div>
        );
      })()}
      {(() => {
        const actions = pluginContribs
          .filter((b) => !b.disabledSlots.includes('composerActions') && b.contributes.composerActions.length > 0)
          .flatMap((b) => b.contributes.composerActions.map((a) => ({ bundle: b, action: a })))
          .slice(0, 8);
        if (actions.length === 0 || props.busy) return null;
        return (
          <div className="option-chips plugin-composer-actions">
            {actions.map(({ bundle, action }) => (
              <button
                key={`${bundle.pluginId}:${action.id}`}
                type="button"
                className="option-chip"
                onClick={() => void triggerPluginAction(bundle, action, 'composer')}
              >
                {action.label}
              </button>
            ))}
          </div>
        );
      })()}
      {toolsDrawerOpen && !props.busy && (
        <div className="composer-tools-drawer">
          <button type="button" className="secondary" disabled={helpingWrite || !props.profileId} onClick={() => void helpWrite()}>
            {helpingWrite ? '起草中…' : '帮我写'}
          </button>
          <button type="button" className="secondary" disabled={!props.profileId} onClick={() => { setToolsDrawerOpen(false); void props.onSend('（请接着上一楼自然往下续写）'); }}>
            接着写
          </button>
          {pluginContribs
            .filter((b) => !b.disabledSlots.includes('composerTools') && b.contributes.composerTools.length > 0)
            .flatMap((b) => b.contributes.composerTools.map((tool) => ({ bundle: b, tool })))
            .slice(0, 8)
            .map(({ bundle, tool }) => (
              <button
                key={`${bundle.pluginId}:${tool.id}`}
                type="button"
                className="secondary"
                onClick={() => { setToolsDrawerOpen(false); void triggerPluginAction(bundle, tool, 'composer'); }}
              >
                {tool.label}
              </button>
            ))}
        </div>
      )}
      <div className="composer" style={{ position: 'relative' }}>
        <textarea ref={composerRef} {...uia(UIA_IDS.chat.composer, '对话输入框')} value={draft} onChange={(event) => setDraft(event.target.value)} onKeyDown={(event) => { if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) { event.preventDefault(); submit(); } }} placeholder={props.profileId ? (isMobile ? '输入你的行动或对白…' : '输入你的行动或对白…  Ctrl + Enter 发送') : '请先在右上角选择或配置模型'} disabled={props.busy} rows={isMobile ? 2 : 3} />
        {pendingDiceOutcome && showDiceOutcome && !props.busy && (
          <div className="composer-dice-note" role="status" aria-live="polite">
            <Dices size={12} />
            <span>{pendingDiceOutcome}</span>
            <button type="button" className="icon-button" aria-label="清除掷骰结果" onClick={() => { setPendingDiceOutcome(''); setSelectedSuggestionIdx(null); }}><X size={12} /></button>
          </div>
        )}
        {sendMenuOpen && !props.busy && (
          <div className="composer-send-menu" role="menu">
            <button
              type="button"
              className="actions-menu-item"
              disabled={!draft.trim()}
              onClick={() => {
                const text = draft.trim();
                setSendMenuOpen(false);
                if (!text) return;
                setDraft('');
                void props.onSend(`（旁白：${text}）`);
              }}
            >
              以旁白身份发
            </button>
            <button
              type="button"
              className="actions-menu-item"
              onClick={() => { setSendMenuOpen(false); void helpWrite(); }}
            >
              帮我写一句
            </button>
            <button
              type="button"
              className="actions-menu-item"
              onClick={() => setSendMenuOpen(false)}
            >
              取消
            </button>
          </div>
        )}
        <div className="composer-bottom">
          <button
            type="button"
            className={`icon-button${toolsDrawerOpen ? ' active' : ''}`}
            aria-label="更多输入工具"
            disabled={props.busy}
            onClick={() => setToolsDrawerOpen((v) => !v)}
          >
            +
          </button>
          {shouldShowWebSearchEntry(webSearchEnabled) && <button type="button" className="web-search-chip" {...uia(UIA_IDS.chat.webSearch, '联网搜索')} title="联网搜索插件已启用：模型可调用 web_search / fetch_url；点击前往插件设置" onClick={props.onOpenSettings}><Globe size={13} />联网</button>}
          <span>{isMobile ? `${draft.length} 字` : `${draft.length} 字 · Enter 换行 · Ctrl + Enter 发送`}</span>
          {props.busy ? (
            <button className="stop-button" {...uia(UIA_IDS.chat.stop, '停止并保留')} onClick={() => void props.onStop()}><Square size={14} fill="currentColor" />停止并保留</button>
          ) : (
            <button
              className="send-button"
              {...uia(UIA_IDS.chat.send, '发送')}
              disabled={!draft.trim() || !props.profileId}
              onClick={submit}
              onContextMenu={(e) => { e.preventDefault(); setSendMenuOpen((v) => !v); }}
              onTouchStart={() => {
                if (sendLongPressRef.current) clearTimeout(sendLongPressRef.current);
                sendLongPressRef.current = setTimeout(() => { setSendMenuOpen(true); }, 500);
              }}
              onTouchEnd={() => {
                if (sendLongPressRef.current) { clearTimeout(sendLongPressRef.current); sendLongPressRef.current = null; }
              }}
            >
              <Send size={16} />发送
            </button>
          )}
        </div>
      </div>
    </div>
    {props.frameContext && props.frameContext.scripts.length > 0 && (
      <ScriptOverlay
        ref={scriptOverlayRef}
        chatId={props.chat.id}
        profileId={props.profileId}
        data={props.frameContext.data}
        messageIndex={Math.max(0, props.messages.length - 1)}
        scripts={props.frameContext.scripts}
        visible={props.scriptOverlayVisible ?? true}
        onButtonsChange={setScriptButtons}
        onSend={props.onFrameSend}
        onInput={props.onFrameInput ?? ((text) => fillDraft(text))}
        onTrigger={props.onFrameTrigger}
        onSetMessage={props.onFrameSetMessage}
        onMutated={props.onFrameMutated}
        notify={props.notify}
      />
    )}
    <IllustrationDrawer
      open={props.galleryOpen}
      chatId={props.chat.id}
      records={props.illustrations}
      onClose={props.onGalleryClose}
      onSelect={props.onSelectIllustration}
      onReroll={props.onRerollIllustration}
      onDelete={props.onDeleteIllustration}
      onJumpToMessage={(messageId) => {
        const match = props.messages.find((item) => item.id === messageId);
        if (match) void jumpTo(match);
        else document.getElementById(`message-${messageId}`)?.scrollIntoView({ behavior: 'smooth', block: 'center' });
      }}
    />
  </main>;
}
