import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type CSSProperties } from 'react';
import { LoaderCircle, MessageSquare } from './icons';
import type { AcuDiceSuggestion, CharacterCard, ChatSummary, FrameContext, GenerationEvent, Illustration, Message, ModelProfile, PluginContributionBundle, PluginSlotAction } from '../types';
import { api } from '../lib/api';
import { nextAutoScroll } from '../lib/generation';
import { readChatDraft, useChatDraft } from '../lib/chatDraft';
import { weaveAnchoredIllustrations } from '../lib/illustrator';
import { displayText, splitDisplaySegments } from '../lib/regex';
import { parseReplyTags } from '../lib/tags';
import { MessageContent } from './MessageContent';
import { stopAllFrameAudio } from './CardFrame';
import { ScriptOverlay, type ScriptButtonItem, type ScriptOverlayHandle } from './ScriptOverlay';
import { useMobile } from '../lib/useMobile';
import { uia, UIA_IDS } from '../lib/uia';
import { HistoryReader } from './HistoryReader';
import { FloorSearch } from './chat/FloorSearchBar';
import { IllustrationDrawer } from './chat/IllustrationPanels';
import { MessageItem } from './chat/MessageItem';
import { ChatComposer } from './chat/ChatComposer';

export { FloorSearch };

const EMPTY_ILLUSTRATIONS: Illustration[] = [];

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
  onSend: (text: string, accepted?: () => void) => Promise<void>;
  onResume?: (messageId: number) => Promise<void>;
  onStop: () => Promise<void>;
  onRegenerate: (messageId: number) => Promise<void>;
  onSwipe: (messageId: number, index: number) => Promise<void>;
  onLoadOlder: () => Promise<void>;
  onFork: () => Promise<void>;
  onExport: () => Promise<void>;
  onExportNovel: () => void;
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
  reading: { fontSize: number; lineHeight: number; serif?: boolean };
  onReadingChange: (next: { fontSize: number; lineHeight: number; serif?: boolean }) => void;
  onOpenPlugins?: () => void;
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
  /** 空态的新建对话入口。 */
  onNewChat?: () => void;
}

export function ChatView(props: Props) {
  const isMobile = useMobile();
  const [historyTarget, setHistoryTarget] = useState<Message | null>(null);
  const history = historyTarget?.chatId === props.chat?.id ? historyTarget : null;
  const [draft, setDraft] = useChatDraft(props.chat?.id);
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
  const [illustratingId, setIllustratingId] = useState<number | null>(null);
  const [speakingId, setSpeakingId] = useState<number | null>(null);
  const [editingId, setEditingId] = useState<number | null>(null);
  const [editDraft, setEditDraft] = useState('');
  const [toolsDrawerOpen, setToolsDrawerOpen] = useState(false);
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
  const [actionsMenuId, setActionsMenuId] = useState<number | null>(null);
  const [diceSuggestions, setDiceSuggestions] = useState<AcuDiceSuggestion[]>([]);
  const [rollingSuggestionIdx, setRollingSuggestionIdx] = useState<number | null>(null);
  const [selectedSuggestionIdx, setSelectedSuggestionIdx] = useState<number | null>(null);
  const diceDraftId = props.chat ? `dice:${props.chat.id}` : undefined;
  const [pendingDiceOutcome, setPendingDiceOutcome] = useChatDraft(diceDraftId);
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
    window.addEventListener('parink:setting-changed', onSettingChanged);
    return () => {
      alive = false;
      window.removeEventListener('parink:setting-changed', onSettingChanged);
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
  // 程序化滚动（贴底跟随 / 打开对话跳到底）期间，中间 scroll 事件不能推翻贴底标记。
  const programmaticScrollUntil = useRef(0);
  const markProgrammaticScroll = (ms = 400) => {
    programmaticScrollUntil.current = Date.now() + ms;
  };
  const scrollToBottom = (behavior: ScrollBehavior = 'instant') => {
    const el = scroll.current;
    if (!el) return;
    markProgrammaticScroll();
    el.scrollTo({ top: el.scrollHeight, behavior });
  };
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
    if (stick.current) scrollToBottom(props.generation?.phase === 'running' ? 'instant' : 'smooth');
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
    // 首屏楼层是逐步撑开的（图片、脚本层 iframe、候选行动），跳一次之后高度还会长，
    // 所以每次跳都刷新「程序化滚动」时间窗，让随后长出来的高度继续贴住底部。
    const jump = () => { markProgrammaticScroll(1200); el.scrollTo({ top: el.scrollHeight, behavior: 'instant' }); };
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
    // 高度被撑开时若仍贴底就继续贴住；这里的赋值同样是程序化滚动。
    const keep = () => { if (stick.current) { markProgrammaticScroll(); el.scrollTop = el.scrollHeight; } };
    const observer = new ResizeObserver(keep);
    observer.observe(el);
    for (const child of Array.from(el.children)) {
      observer.observe(child);
    }
    return () => observer.disconnect();
  }, [props.chat?.id, props.messages.length]);
  useEffect(() => { props.onSearchClose(); setHistoryTarget(null); setEditingId(null); setActionsMenuId(null); setSelectedSuggestionIdx(null); stick.current = true; }, [props.chat?.id]);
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
    if (!sentinel || !rootEl || !canLoadOlder || history || typeof IntersectionObserver === 'undefined') return;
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
  }, [canLoadOlder, loadOlderWithAnchor, props.chat?.id, history]);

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
  const fillDraft = useCallback((text: string) => {
    setDraft(text);
    composerRef.current?.focus();
  }, [setDraft]);
  const messageCallbacksRef = useRef({
    onFrameSend: props.onFrameSend,
    onFrameInput: props.onFrameInput,
    onFrameTrigger: props.onFrameTrigger,
    onFrameSetMessage: props.onFrameSetMessage,
    onFrameMutated: props.onFrameMutated,
    notify: props.notify,
    onRedrawIllustration: props.onRedrawIllustration,
    onRerollIllustration: props.onRerollIllustration,
    onDeleteIllustration: props.onDeleteIllustration,
    fillDraft,
  });
  messageCallbacksRef.current = {
    onFrameSend: props.onFrameSend,
    onFrameInput: props.onFrameInput,
    onFrameTrigger: props.onFrameTrigger,
    onFrameSetMessage: props.onFrameSetMessage,
    onFrameMutated: props.onFrameMutated,
    notify: props.notify,
    onRedrawIllustration: props.onRedrawIllustration,
    onRerollIllustration: props.onRerollIllustration,
    onDeleteIllustration: props.onDeleteIllustration,
    fillDraft,
  };
  const hasFrameSend = Boolean(props.onFrameSend);
  const hasFrameTrigger = Boolean(props.onFrameTrigger);
  const hasFrameSetMessage = Boolean(props.onFrameSetMessage);
  const hasFrameMutated = Boolean(props.onFrameMutated);
  const hasNotify = Boolean(props.notify);
  const hasRedrawIllustration = Boolean(props.onRedrawIllustration);
  const hasRerollIllustration = Boolean(props.onRerollIllustration);
  const stableFrameSend = useMemo(
    () => (hasFrameSend ? (text: string, trigger: boolean) => messageCallbacksRef.current.onFrameSend?.(text, trigger) : undefined),
    [hasFrameSend],
  );
  const stableFrameInput = useCallback((text: string) => {
    if (messageCallbacksRef.current.onFrameInput) messageCallbacksRef.current.onFrameInput(text);
    else messageCallbacksRef.current.fillDraft(text);
  }, []);
  const stableFrameTrigger = useMemo(
    () => (hasFrameTrigger ? () => messageCallbacksRef.current.onFrameTrigger?.() : undefined),
    [hasFrameTrigger],
  );
  const stableFrameSetMessage = useMemo(
    () => (hasFrameSetMessage
      ? (index: number, text?: string, swipe?: number) => messageCallbacksRef.current.onFrameSetMessage?.(index, text, swipe)
      : undefined),
    [hasFrameSetMessage],
  );
  const stableFrameMutated = useMemo(
    () => (hasFrameMutated ? () => messageCallbacksRef.current.onFrameMutated?.() : undefined),
    [hasFrameMutated],
  );
  const stableNotify = useMemo(
    () => (hasNotify ? (message: string) => messageCallbacksRef.current.notify?.(message) : undefined),
    [hasNotify],
  );
  const stableRedrawIllustration = useMemo(
    () => (hasRedrawIllustration
      ? (messageId: number, id: string, promptText: string) => messageCallbacksRef.current.onRedrawIllustration!(messageId, id, promptText)
      : undefined),
    [hasRedrawIllustration],
  );
  const stableRerollIllustration = useMemo(
    () => (hasRerollIllustration
      ? (messageId: number, id: string) => messageCallbacksRef.current.onRerollIllustration!(messageId, id)
      : undefined),
    [hasRerollIllustration],
  );
  const stableDeleteIllustration = useCallback(
    (messageId: number, id: string) => messageCallbacksRef.current.onDeleteIllustration(messageId, id),
    [],
  );

  if (!props.chat || !props.card) {
    // 空态是全应用面积最大的留白，必须至少两个可点入口（走查 P1-4）。
    // 入口始终可点：没选卡时由 App 给「先选一张角色卡」的提示，避免空态出现死按钮。
    const canNewChat = Boolean(props.onNewChat);
    return <main className="chat-empty" {...uia(UIA_IDS.chat.empty, '空对话状态')}>
      <div className="empty-orbit" aria-hidden="true"><MessageSquare size={20} /></div>
      <h1>选一张角色卡，或从一段对话继续</h1>
      <div className="empty-actions">
        <button className="primary" disabled={!canNewChat} onClick={() => props.onNewChat?.()}>新建对话</button>
      </div>
    </main>;
  }
  const submit = () => {
    const text = draft.trim();
    if (!text || !props.profileId || props.busy) return;
    const payload = pendingDiceOutcome ? `${text}\n\n${pendingDiceOutcome}` : text;
    const chatId = props.chat!.id;
    void props.onSend(payload, () => {
      if (readChatDraft(chatId) === draft) setDraft('');
      if (diceDraftId && readChatDraft(diceDraftId) === pendingDiceOutcome) setPendingDiceOutcome('');
      setSelectedSuggestionIdx(null);
    }).catch((error) => props.notify?.(String(error)));
  };
  const lastMessage = props.messages.at(-1);
  const latestSeq = lastMessage?.seq;
  const lastAssistant = [...props.messages].reverse().find((message) => message.role === 'assistant');
  const lastAssistantId = lastAssistant?.id;
  const parsedOptions = lastAssistant ? parseReplyTags(lastAssistant.content).options : [];
  const suggestionLabels = new Set(diceSuggestions.map((s) => s.label.trim()));
  const chipOptions = [...new Set([...parsedOptions, ...props.memoryOptions])]
    .filter((opt) => opt && !suggestionLabels.has(opt.trim()))
    .slice(0, 6);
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
  const jumpTo = (message: Message) => {
    if (message.chatId !== props.chat?.id) return;
    const el = document.getElementById(`message-${message.id}`);
    if (history || !el) {
      setHistoryTarget(message);
      props.onSearchClose();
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

  const streamingNew = props.generation && !props.regeneratingId && ['running', 'error', 'cancelled'].includes(props.generation.phase) && props.generation.text;
  return <main className={`chat-workspace${history ? ' is-reading-history' : ''}`} {...uia(UIA_IDS.chat.root, '对话工作区')} style={{
    '--reading-font-size': `${props.reading.fontSize}px`,
    '--reading-line-height': String(props.reading.lineHeight),
    '--reading-font-family': props.reading.serif ? '"Noto Serif SC", "Source Han Serif SC", "Songti SC", SimSun, serif' : 'var(--font-ui)',
  } as CSSProperties}>
    {props.searchOpen && <FloorSearch key={props.chat.id} onSearch={props.onSearch} onClose={props.onSearchClose}
      onJump={async (message) => {
        jumpTo(message);
        if (isMobile) props.onSearchClose();
      }} />}
    {history && <HistoryReader key={history.id} target={history} card={props.card}
      latestSeq={props.messages.at(-1)?.seq ?? history.seq}
      displayRegexScripts={props.frameContext?.displayRegexScripts}
      illustrationsByMsg={illustrationsByMsg}
      onClose={() => {
        stick.current = true;
        setHistoryTarget(null);
        requestAnimationFrame(() => {
          const el = scroll.current;
          if (el) { markProgrammaticScroll(); el.scrollTo({ top: el.scrollHeight, behavior: 'instant' }); }
        });
      }} />}
    <div className="messages" {...uia(UIA_IDS.chat.messages, '消息列表')} ref={scroll} onScroll={(event) => {
      const target = event.currentTarget;
      lastVerticalScrollAtRef.current = Date.now();
      const programmatic = Date.now() < programmaticScrollUntil.current;
      stick.current = nextAutoScroll(target.scrollHeight - target.scrollTop - target.clientHeight, programmatic);
    }}>
      <div ref={topSentinelRef} className="history-sentinel" aria-hidden="true" />
      <div className="history-actions"><button className="text-button" {...uia(UIA_IDS.chat.loadOlder, '加载更早楼层')} onClick={() => void loadOlderWithAnchor()} disabled={!canLoadOlder || loadingOlder}><span>{loadingOlder ? '加载中…' : '加载更早楼层'}</span></button></div>
      {props.messages.map((message, messageIndex) => {
        const replaced = props.regeneratingId === message.id && props.generation?.text;
        const content = replaced ? props.generation!.text : message.content;
        const floorIllustrations = message.role === 'assistant' ? (illustrationsByMsg.get(message.id) ?? EMPTY_ILLUSTRATIONS) : EMPTY_ILLUSTRATIONS;
        const inlineCandidates = message.role === 'assistant' ? (inlineByMsg.get(message.id) ?? EMPTY_ILLUSTRATIONS) : EMPTY_ILLUSTRATIONS;
        const stripRecords = replaced ? floorIllustrations : (stripByMsg.get(message.id) ?? EMPTY_ILLUSTRATIONS);
        return (
          <MessageItem
            key={message.id}
            message={message}
            messageIndex={messageIndex}
            chatId={props.chat!.id}
            card={props.card!}
            profileId={props.profileId}
            latestSeq={latestSeq}
            content={content}
            rendered={renderedFloors[String(message.id)]}
            displayRegexScripts={props.frameContext?.displayRegexScripts ?? null}
            frameData={props.frameContext?.data ?? null}
            inlineCandidates={inlineCandidates}
            stripRecords={stripRecords}
            hasAnyIllustration={props.illustrations.some((record) => record.messageId === message.id)}
            isLastMessage={message.id === lastMessageId}
            isLastAssistant={message.id === lastAssistantId}
            isMobile={isMobile}
            busy={props.busy}
            editing={editingId === message.id}
            editDraft={editDraft}
            recomputing={recomputingId === message.id}
            illustrating={illustratingId === message.id}
            speaking={speakingId === message.id}
            menuOpen={actionsMenuId === message.id}
            canEditAndRecompute={Boolean(props.onEditMessageAndRecompute)}
            canDebug={Boolean(props.onDebug)}
            actionsMenuRef={actionsMenuRef}
            touchStartRef={touchStartRef}
            lastVerticalScrollAtRef={lastVerticalScrollAtRef}
            pluginContribs={pluginContribs}
            onEditDraftChange={setEditDraft}
            onStartEdit={startEdit}
            onCancelEdit={() => setEditingId(null)}
            onSaveEdit={saveEdit}
            onSaveEditAndRecompute={saveEditAndRecompute}
            onToggleActionsMenu={(id) => setActionsMenuId(actionsMenuId === id ? null : id)}
            onCloseActionsMenu={() => setActionsMenuId(null)}
            onSwipe={props.onSwipe}
            onRegenerate={props.onRegenerate}
            onIllustrate={async (id) => {
              setIllustratingId(id);
              try {
                await props.onIllustrate(id);
              } finally {
                setIllustratingId(null);
              }
            }}
            onRedrawIllustration={stableRedrawIllustration}
            onRerollIllustration={stableRerollIllustration}
            onDeleteIllustration={stableDeleteIllustration}
            onSelectIllustration={props.onSelectIllustration}
            onForkFrom={props.onForkFrom}
            onReview={props.onReview}
            onDebug={props.onDebug}
            onSpeak={speak}
            onDeleteAfter={props.onDeleteAfter}
            onTriggerPluginAction={(bundle, act, targetMsg) => triggerPluginAction(bundle, act, 'message', targetMsg)}
            onFrameSend={stableFrameSend}
            onFrameInput={stableFrameInput}
            onFrameTrigger={stableFrameTrigger}
            onFrameSetMessage={stableFrameSetMessage}
            onFrameMutated={stableFrameMutated}
            notify={stableNotify}
          />
        );
      })}
      {streamingNew && <article className="message assistant streaming"><div className="message-meta"><span className={`role-dot assistant`} /><strong>{props.card.name}</strong><span>生成中</span></div><MessageContent card={props.card} message={{ id: -1, chatId: props.chat.id, seq: (props.messages.at(-1)?.seq ?? -1) + 1, role: 'assistant', content: props.generation!.text, createdAt: Date.now(), variables: null, swipes: null, swipeId: 0 }} maxSeq={(props.messages.at(-1)?.seq ?? 0) + 1} content={props.generation!.text} streaming /></article>}
      {props.busy && !props.generation?.text && <div className="thinking"><LoaderCircle size={16} className="spin" />正在生成回复…</div>}
    </div>
    <ChatComposer
      card={props.card}
      profileId={props.profileId}
      busy={props.busy}
      generation={props.generation}
      speechError={speechError}
      lastMessage={lastMessage}
      draft={draft}
      composerRef={composerRef}
      diceSuggestions={diceSuggestions}
      chipOptions={chipOptions}
      rollingSuggestionIdx={rollingSuggestionIdx}
      selectedSuggestionIdx={selectedSuggestionIdx}
      pendingDiceOutcome={pendingDiceOutcome}
      showDiceOutcome={showDiceOutcome}
      scriptButtons={scriptButtons}
      pluginContribs={pluginContribs}
      toolsDrawerOpen={toolsDrawerOpen}
      composerUia={uia(UIA_IDS.chat.composer, '对话输入框')}
      sendUia={uia(UIA_IDS.chat.send, '发送')}
      stopUia={uia(UIA_IDS.chat.stop, '停止并保留')}
      onDraftChange={setDraft}
      onSubmit={submit}
      onStop={props.onStop}
      onResume={props.onResume}
      onPickSuggestion={pickSuggestion}
      onPickProseOption={(option) => { setSelectedSuggestionIdx(null); setPendingDiceOutcome(''); fillDraft(option); }}
      onClearDiceOutcome={() => { setPendingDiceOutcome(''); setSelectedSuggestionIdx(null); }}
      onClickScriptButton={(script, name) => scriptOverlayRef.current?.clickButton(script, name)}
      onOpenPlugins={props.onOpenPlugins}
      onTriggerPluginAction={(bundle, action) => triggerPluginAction(bundle, action, 'composer')}
      onToggleToolsDrawer={() => setToolsDrawerOpen((v) => !v)}
      onCloseToolsDrawer={() => setToolsDrawerOpen(false)}
    />
    {props.frameContext && props.frameContext.scripts.length > 0 && (
      <ScriptOverlay
        ref={scriptOverlayRef}
        chatId={props.chat.id}
        profileId={props.profileId}
        data={props.frameContext.data}
        messageIndex={Math.max(0, props.messages.length - 1)}
        scripts={props.frameContext.scripts}
        visible={(props.scriptOverlayVisible ?? true) && !history}
        onButtonsChange={setScriptButtons}
        onSend={stableFrameSend}
        onInput={stableFrameInput}
        onTrigger={stableFrameTrigger}
        onSetMessage={stableFrameSetMessage}
        onMutated={stableFrameMutated}
        notify={stableNotify}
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
