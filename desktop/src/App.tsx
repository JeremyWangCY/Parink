import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { listen } from '@tauri-apps/api/event';
import { open, save } from '@tauri-apps/plugin-dialog';
import { ChevronLeft, Database, MoreVertical, X } from './components/icons';
import { TopBar } from './components/TopBar';
import { WindowGrips } from './components/WindowGrips';
import { Sidebar } from './components/Sidebar';
import { MobileLibrary, type MobileSettingsTab } from './components/MobileLibrary';
import { ChatView } from './components/ChatView';
import { Inspector } from './components/Inspector';
import { useMobile } from './lib/useMobile';
import { useBackHandler } from './lib/backStack';
import { SettingsCenter } from './components/SettingsCenter';
import { CardStudio } from './components/CardStudio';
import { WorldbookLibrary } from './components/WorldbookLibrary';
import { Workbench } from './components/Workbench';
import { StoryPanel } from './components/StoryPanel';
import { DicePanel } from './components/DicePanel';
import { DebugDialog } from './components/DebugDialog';
import { ReviewDialog } from './components/ReviewDialog';
import { PluginSheet } from './components/PluginSheet';
import { MobilePluginBridge } from './components/MobilePluginBridge';
import { StageDrawer, loadBookmarks, saveBookmarks, type FloorBookmark, type ReadingLayout, type StageTab } from './components/StageDrawer';
import { pickAndSmartImport } from './lib/smartImport';
import { MessageContent } from './components/MessageContent';
import { ConfirmProvider, useConfirm } from './components/ConfirmDialog';
import { api, onGeneration } from './lib/api';
import { parseReplyTags } from './lib/tags';
import { isBrowserPreview } from './lib/previewMock';
import { APP_VERSION, checkGithubUpdate } from './lib/version';
import { watchTheme } from './lib/theme';
import { generationReducer, type GenerationState } from './lib/generation';
import type { CardSummary, CharacterCard, ChatSummary, DocumentSummary, FrameContext, Illustration, Message, ModelProfile, ReviewRecord } from './types';

export default function App() {
  return (
    <ConfirmProvider>
      <AppContent />
    </ConfirmProvider>
  );
}

function AppContent() {
  const confirm = useConfirm();
  const isMobile = useMobile();
  const [mobileRoute, setMobileRoute] = useState<'library' | 'chat'>('library');
  const [mobileInspectorOpen, setMobileInspectorOpen] = useState(false);
  const [mobileChatMenuOpen, setMobileChatMenuOpen] = useState(false);
  const [cards, setCards] = useState<CardSummary[]>([]);
  const [covers, setCovers] = useState<Record<string, string>>({});
  const [chats, setChats] = useState<ChatSummary[]>([]);
  const [recentChats, setRecentChats] = useState<ChatSummary[]>([]);
  const [selectedCard, setSelectedCard] = useState<CardSummary | null>(null);
  const [card, setCard] = useState<CharacterCard | null>(null);
  const [chat, setChat] = useState<ChatSummary | null>(null);
  const [messages, setMessages] = useState<Message[]>([]);
  const [profiles, setProfiles] = useState<ModelProfile[]>([]);
  const [profileId, setProfileId] = useState('');
  const [generation, setGeneration] = useState<GenerationState | null>(null);
  const [busy, setBusy] = useState(false);
  const [regeneratingId, setRegeneratingId] = useState<number | null>(null);
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [settingsInitialTab, setSettingsInitialTab] = useState<MobileSettingsTab>(null);
  const openSettings = useCallback((initialTab: MobileSettingsTab = null) => {
    setSettingsInitialTab(initialTab);
    setSettingsOpen(true);
  }, []);
  const [cardStudioId, setCardStudioId] = useState<string | null>(null);
  const [worldbookOpen, setWorldbookOpen] = useState(false);
  const [worldbookInitialName, setWorldbookInitialName] = useState<string | null>(null);
  const [worldbooksRevision, setWorldbooksRevision] = useState(0);
  const openWorldbooks = useCallback((bookName: string | null = null) => {
    setWorldbookInitialName(bookName);
    setWorldbookOpen(true);
  }, []);
  const [openingPicker, setOpeningPicker] = useState(false);
  const [previewOpeningIndex, setPreviewOpeningIndex] = useState<number | null>(null);
  const [frameContext, setFrameContext] = useState<FrameContext | null>(null);
  const [notice, setNotice] = useState('');
  useEffect(() => {
    if (!notice) return;
    // 错误类提示保留直到手动关闭（符合 #138），普通状态反馈 4 秒后自动收起（符合 #82）
    if (/失败|错误|报错|异常|error/i.test(notice)) return;
    const timer = setTimeout(() => setNotice(''), 4000);
    return () => clearTimeout(timer);
  }, [notice]);
  const [workbenchId, setWorkbenchId] = useState<string | null>(null);
  const [storyOpen, setStoryOpen] = useState(false);
  const [diceOpen, setDiceOpen] = useState(false);
  const [pluginSheetOpen, setPluginSheetOpen] = useState(false);
  const [uiPlugins, setUiPlugins] = useState<DocumentSummary[]>([]);
  const [inspectorDialog, setInspectorDialog] = useState<'card' | 'prompt' | 'run' | null>(null);
  const [debugMessageId, setDebugMessageId] = useState<number | null>(null);
  const [reviewRecord, setReviewRecord] = useState<ReviewRecord | null>(null);
  const [illustrations, setIllustrations] = useState<Illustration[]>([]);
  const [memoryOptions, setMemoryOptions] = useState<string[]>([]);
  // 最后一楼 assistant 的指纹：长度或内容变了才重算选项，避免流式期间每次 setState 都打 IPC。
  const lastAssistantSignature = useMemo(() => {
    const last = [...messages].reverse().find((message) => message.role === 'assistant');
    return last ? `${last.id}:${last.content.length}` : '';
  }, [messages]);
  const [pluginDraft, setPluginDraft] = useState<{ id: number; text: string } | null>(null);
  const [externalDiceOutcome, setExternalDiceOutcome] = useState<{ id: number; text: string } | null>(null);
  const [pluginSend, setPluginSend] = useState<{ id: number; text: string } | null>(null);
  const [reading, setReading] = useState<{ fontSize: number; lineHeight: number; serif?: boolean; layout?: ReadingLayout }>({ fontSize: 16, lineHeight: 1.75, serif: false, layout: 'bubble' });
  const [stageOpen, setStageOpen] = useState(false);
  const [stageTab, setStageTab] = useState<StageTab>('session');
  const [bookmarks, setBookmarks] = useState<FloorBookmark[]>([]);
  const [immersed, setImmersed] = useState(false);
  const [galleryOpen, setGalleryOpen] = useState(false);
  const [searchOpen, setSearchOpen] = useState(false);

  // Android / 移动端系统返回栈：按层级顺序注册，最晚打开的浮层最先响应返回
  useBackHandler(isMobile && mobileRoute === 'chat', () => {
    setMobileChatMenuOpen(false);
    setMobileInspectorOpen(false);
    setMobileRoute('library');
  });
  useBackHandler(galleryOpen, () => setGalleryOpen(false));
  useBackHandler(searchOpen, () => setSearchOpen(false));
  useBackHandler(mobileInspectorOpen, () => setMobileInspectorOpen(false));
  useBackHandler(mobileChatMenuOpen, () => setMobileChatMenuOpen(false));
  useBackHandler(Boolean(workbenchId), () => setWorkbenchId(null));
  useBackHandler(storyOpen, () => setStoryOpen(false));
  useBackHandler(diceOpen, () => setDiceOpen(false));
  useBackHandler(pluginSheetOpen, () => setPluginSheetOpen(false));
  useBackHandler(stageOpen, () => setStageOpen(false));
  useBackHandler(debugMessageId !== null, () => setDebugMessageId(null));
  useBackHandler(Boolean(reviewRecord), () => setReviewRecord(null));
  useBackHandler(openingPicker, () => {
    if (previewOpeningIndex !== null) {
      setPreviewOpeningIndex(null);
    } else {
      setOpeningPicker(false);
    }
  });
  const changeReading = useCallback((next: { fontSize: number; lineHeight: number; serif?: boolean; layout?: ReadingLayout }) => {
    setReading(next);
    void api.settingSet('reading_font_size', String(next.fontSize)).catch(() => undefined);
    void api.settingSet('reading_line_height', String(next.lineHeight)).catch(() => undefined);
    void api.settingSet('reading_serif', next.serif ? 'true' : 'false').catch(() => undefined);
    if (next.layout) void api.settingSet('reading_layout', next.layout).catch(() => undefined);
  }, []);
  const applyReadingFromSettings = useCallback((settings: Record<string, string>) => {
    const size = Number(settings.reading_font_size ?? 16);
    const line = Number(settings.reading_line_height ?? 1.75);
    const layout: ReadingLayout = settings.reading_layout === 'novel' ? 'novel' : settings.reading_layout === 'vn' ? 'vn' : 'bubble';
    setReading({
      fontSize: Number.isFinite(size) && size >= 12 && size <= 24 ? size : 16,
      lineHeight: Number.isFinite(line) && line >= 1.2 && line <= 2.4 ? line : 1.75,
      serif: settings.reading_serif === 'true',
      layout,
    });
  }, []);
  useEffect(() => {
    setBookmarks(loadBookmarks(chat?.id ?? null));
  }, [chat?.id]);
  const toggleBookmark = useCallback((message: Message) => {
    if (!chat) return;
    setBookmarks((cur) => {
      const exists = cur.some((b) => b.messageId === message.id);
      const next = exists
        ? cur.filter((b) => b.messageId !== message.id)
        : [{ messageId: message.id, seq: message.seq, snippet: message.content.replace(/\s+/g, ' ').slice(0, 60), at: Date.now() }, ...cur];
      saveBookmarks(chat.id, next);
      setNotice(exists ? '已移除书签' : `已为第 ${message.seq} 楼添加书签`);
      return next;
    });
  }, [chat]);
  const bookmarkedIds = useMemo(() => new Set(bookmarks.map((b) => b.messageId)), [bookmarks]);
  const loadReading = useCallback(async () => {
    try {
      applyReadingFromSettings(await api.settingsBundle());
    } catch { /* 读取失败沿用默认阅读参数 */ }
  }, [applyReadingFromSettings]);
  const refreshUiPlugins = useCallback(async () => {
    if (typeof api.listUiPlugins !== 'function') return;
    try { setUiPlugins(await api.listUiPlugins()); } catch { setUiPlugins([]); }
  }, []);
  useEffect(() => { void refreshUiPlugins(); }, [refreshUiPlugins]);

  useEffect(() => {
    if (!isMobile || typeof api.recentChats !== 'function') return;
    void api.recentChats().then(setRecentChats).catch(() => undefined);
  }, [isMobile, cards.length, chats.length, mobileRoute]);

  const refreshChats = useCallback(async (cardId: string) => {
    const next = await api.listChats(cardId);
    setChats(next);
    return next;
  }, []);
  const openChat = useCallback(async (next: ChatSummary) => {
    setChat(next); setGeneration(null); setRegeneratingId(null); setIllustrations([]);
    const [nextCard, nextMessages, nextIllustrations] = await Promise.all([api.readCard(next.cardId), api.listMessages(next.id, undefined, 30), api.listIllustrations(next.id)]);
    setCard(nextCard); setMessages(nextMessages); setIllustrations(nextIllustrations);
  }, []);
  const selectCard = useCallback(async (next: CardSummary) => {
    setSelectedCard(next); setChat(null); setMessages([]); setGeneration(null); setIllustrations([]); setFrameContext(null);
    const [nextCard, nextChats] = await Promise.all([api.readCard(next.id), api.listChats(next.id)]);
    setCard(nextCard); setChats(nextChats);
  }, []);
  const reloadMessages = useCallback(async () => { if (chat) setMessages(await api.listMessages(chat.id)); }, [chat]);
  const refreshFrameContext = useCallback(async (targetChatId?: string) => {
    const id = targetChatId ?? chat?.id;
    if (!id || typeof api.frameContext !== 'function') { setFrameContext(null); return; }
    try { setFrameContext(await api.frameContext(id)); } catch { setFrameContext(null); }
  }, [chat?.id]);

  useEffect(() => {
    void refreshFrameContext(chat?.id);
  }, [chat?.id, messages.length, card, refreshFrameContext]);

  useEffect(() => {
    if (!chat) { setMemoryOptions([]); return; }
    let active = true;
    Promise.all([
      api.getMemory(chat.id).catch(() => null),
      typeof api.acuDiceState === 'function' ? api.acuDiceState(chat.id).catch(() => null) : Promise.resolve(null),
    ]).then(async ([memory, acu]) => {
      if (!active) return;
      const stored = memory?.options?.items ?? [];
      const chips = acu?.tableChips ?? [];
      // 正文这一楼的候选行动要落到记忆里（Kotlin `MemoryStore.options` 同款），
      // 否则切楼 / 重启后只剩表驱动的那几条，正文选项凭空消失。
      const lastAssistant = [...messages].reverse().find((message) => message.role === 'assistant');
      const parsed = lastAssistant ? parseReplyTags(lastAssistant.content).options : [];
      let base = stored;
      if (parsed.length > 0 && JSON.stringify(parsed) !== JSON.stringify(stored)) {
        try {
          const saved = await api.saveMemoryOptions(chat.id, parsed);
          base = saved.options?.items ?? parsed;
        } catch {
          base = parsed;
        }
      }
      if (!active) return;
      setMemoryOptions(Array.from(new Set([...base, ...chips])).filter(Boolean));
    });
    return () => { active = false; };
  }, [chat?.id, messages.length, lastAssistantSignature]);

  useEffect(() => {
    let active = true;
    let disposeTheme = () => undefined as void;
    void Promise.all([api.listCards(), api.listProfiles(), api.settingsBundle()]).then(([nextCards, nextProfiles, settings]) => {
      if (!active) return;
      setCards(nextCards); setProfiles(nextProfiles);
      const saved = settings.default_profile_id ?? '';
      setProfileId(nextProfiles.some((item) => item.id === saved) ? saved : nextProfiles[0]?.id ?? '');
      applyReadingFromSettings(settings);
      disposeTheme = watchTheme((settings.theme as 'dark' | 'light' | 'system') ?? 'light');
    }).catch((error) => setNotice(String(error)));
    return () => { active = false; disposeTheme(); };
  }, [applyReadingFromSettings]);

  const chooseProfile = useCallback((id: string) => {
    setProfileId(id);
    void api.settingSet('default_profile_id', id).catch(() => undefined);
  }, []);

  useEffect(() => {
    let active = true;
    void Promise.all(cards.filter((item) => item.hasCover).map(async (item) => [item.id, await api.cardCover(item.id)] as const)).then((entries) => {
      if (active) setCovers(Object.fromEntries(entries.filter((entry): entry is readonly [string, string] => entry[1] !== null).map(([id, url]) => [id, url])));
    }).catch(() => { if (active) setCovers({}); });
    return () => { active = false; };
  }, [cards]);

  useEffect(() => {
    if (isBrowserPreview()) return;
    const timer = window.setTimeout(() => {
      void api.settingsBundle().then(async (bundle) => {
        if (bundle.auto_check_update === 'false') return;
        const result = await checkGithubUpdate(APP_VERSION);
        if (result.hasUpdate) {
          setNotice(`发现新版本 Parink v${result.latestVersion}，可到「设置 → 关于」下载更新`);
        }
      }).catch(() => {});
    }, 3000);
    return () => window.clearTimeout(timer);
  }, []);

  useEffect(() => {
    const unlisten = onGeneration((event) => {
      if (event.chatId !== chat?.id) return;
      if (event.phase === 'error' && event.error) {
        setNotice(`${event.error}（可在「设置 → 日志」查看详情）`);
      }
      setGeneration((current) => generationReducer(current, event));
    });
    return () => { void unlisten.then((dispose) => dispose()); };
  }, [chat?.id]);

  const keyStateRef = useRef({ chat, busy, immersed, fork: () => undefined as void });
  useEffect(() => {
    const keyboard = (event: KeyboardEvent) => {
      const state = keyStateRef.current;
      if (event.ctrlKey && event.key === ',') { event.preventDefault(); setSettingsOpen(true); }
      if (event.ctrlKey && event.shiftKey && event.key.toLowerCase() === 'b' && state.chat && !state.busy) { event.preventDefault(); state.fork(); }
      if (event.key === 'Escape' && state.immersed) { event.preventDefault(); setImmersed(false); return; }
      if (event.key === 'Escape' && state.busy && state.chat) void api.stopGeneration(state.chat.id);
    };
    window.addEventListener('keydown', keyboard);
    return () => window.removeEventListener('keydown', keyboard);
  }, []);

  const importCard = async () => {
    try {
      const report = await pickAndSmartImport({
        activeCardId: selectedCard?.id ?? null,
        onPluginPreview: async (preview) =>
          confirm({
            title: `安装插件「${preview.name}」v${preview.version}`,
            message: `${preview.description || '无描述'}\n\n声明权限：${preview.permissions.join('、') || '无'}`,
            confirmLabel: '确认安装',
          }),
      });
      if (!report) return;
      const nextCards = await api.listCards();
      setCards(nextCards);
      if (report.items.some((i) => i.ok && i.kind === 'plugin')) {
        void refreshUiPlugins();
      }
      if (report.items.some((i) => i.ok && i.kind === 'card') && nextCards.length > 0) {
        await selectCard(nextCards[0]);
      }
      setNotice(report.summary);
    } catch (error) { setNotice(`导入失败：${String(error)}`); }
  };
  const importChat = async () => {
    if (!selectedCard) return;
    try {
      const path = await open({ multiple: false, filters: [{ name: 'SillyTavern JSONL', extensions: ['jsonl'] }] });
      if (!path) return;
      const imported = await api.importChat(selectedCard.id, path);
      await refreshChats(selectedCard.id);
      await openChat(imported);
      setNotice(`已导入对话「${imported.title}」`);
    } catch (error) { setNotice(`导入对话失败：${String(error)}`); }
  };
  const deleteCard = async (target: CardSummary) => {
    const confirmed = await confirm({
      title: '删除角色卡',
      message: `删除「${target.name}」及其全部对话？此操作不可撤销。`,
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    await api.deleteCard(target.id);
    const next = await api.listCards(); setCards(next);
    if (selectedCard?.id === target.id) { setSelectedCard(null); setCard(null); setChat(null); setChats([]); setMessages([]); setIllustrations([]); }
  };
  const createChat = async (openingId?: string) => {
    if (!selectedCard) return;
    try {
      const created = await api.createChat(selectedCard.id, openingId);
      setOpeningPicker(false); setPreviewOpeningIndex(null); await refreshChats(selectedCard.id); await openChat(created);
    } catch (error) { setNotice(String(error)); }
  };
  const newChat = async () => {
    if (!selectedCard) return;
    const openings = card ? [{ id: 'primary', text: card.firstMes }, ...card.alternateGreetings.map((text, index) => ({ id: `alternate:${index}`, text }))].filter((item) => item.text.trim()) : [];
    if (openings.length > 1) { setPreviewOpeningIndex(null); setOpeningPicker(true); } else await createChat(openings[0]?.id);
  };
  const runGeneration = async (input?: string, replaceMessageId?: number, note?: string) => {
    if (!chat) return;
    let finalInput = input;
    // 1. 插件斜杠命令（/cmd args）优先拦截处理
    if (finalInput && !replaceMessageId && finalInput.trimStart().startsWith('/') && typeof api.runPluginCommand === 'function') {
      const trimmed = finalInput.trim();
      const spaceIdx = trimmed.indexOf(' ');
      const cmdName = (spaceIdx > 0 ? trimmed.slice(1, spaceIdx) : trimmed.slice(1)).trim();
      const cmdArgs = spaceIdx > 0 ? trimmed.slice(spaceIdx + 1).trim() : '';
      if (cmdName) {
        try {
          const res = await api.runPluginCommand(cmdName, cmdArgs, chat.id, profileId || undefined);
          if (res?.handled) {
            if (res.output) setNotice(`${res.pluginName}：${res.output}`);
            await reloadMessages();
            void refreshFrameContext(chat.id);
            return;
          }
        } catch (err) {
          setNotice(`命令 /${cmdName} 出错：${String(err)}`);
          return;
        }
      }
    }
    // 2. 插件 beforeSend 钩子：允许改写用户输入或拦截发送
    if (finalInput && !replaceMessageId && typeof api.pluginBeforeSend === 'function') {
      try {
        const outcome = await api.pluginBeforeSend(chat.id, finalInput, profileId || undefined);
        if (outcome?.cancelled) {
          if (outcome.reply) setNotice(outcome.reply);
          await reloadMessages();
          return;
        }
        if (typeof outcome?.text === 'string') {
          finalInput = outcome.text;
        }
      } catch {
        // 钩子异常不阻塞正常发言
      }
    }
    if (!profileId) { setSettingsOpen(true); return; }
    setBusy(true); setGeneration(null); setRegeneratingId(replaceMessageId ?? null);
    if (finalInput) {
      const optimistic: Message = { id: -Date.now(), chatId: chat.id, seq: (messages.at(-1)?.seq ?? -1) + 1, role: 'user', content: finalInput, createdAt: Date.now(), variables: null, swipes: null, swipeId: 0 };
      setMessages((current) => [...current, optimistic]);
    }
    try { await api.generate(chat.id, profileId, finalInput, replaceMessageId, note); }
    catch (error) { setNotice(String(error)); }
    finally {
      setBusy(false); setRegeneratingId(null);
      const [, refreshedChats] = await Promise.all([reloadMessages(), refreshChats(chat.cardId)]);
      void refreshFrameContext(chat.id);
      setGeneration((current) => current ? { ...current, text: '' } : null);
      const current = refreshedChats.find((item) => item.id === chat.id);
      if (current) setChat(current);
    }
  };
  useEffect(() => {
    if (isBrowserPreview()) return;
    let disposed = false;
    let unlisten: (() => void) | undefined;
    void listen<{ plugin: string; chatId?: string | null; effect: { type: string; text: string } }>('plugin-notice', (event) => {
      if (disposed) return;
      const { plugin, chatId: target, effect } = event.payload;
      if (target && chat?.id && target !== chat.id) return;
      if (effect.type === 'toast') setNotice(`${plugin}：${effect.text}`);
      const chatVisible = Boolean(chat) && !settingsOpen && !cardStudioId && !workbenchId && !storyOpen && !diceOpen && !reviewRecord;
      if (effect.type === 'input' && chatVisible) setPluginDraft({ id: Date.now(), text: effect.text });
      if (effect.type === 'send' && chatVisible) setPluginSend({ id: Date.now(), text: effect.text });
    }).then((dispose) => { if (disposed) dispose(); else unlisten = dispose; });
    return () => { disposed = true; unlisten?.(); };
  }, [chat?.id, settingsOpen, cardStudioId, workbenchId, storyOpen, diceOpen, reviewRecord]);
  useEffect(() => {
    if (!pluginSend) return;
    const text = pluginSend.text;
    setPluginSend(null);
    if (busy) return;
    void runGeneration(text);
  }, [pluginSend]);
  const stop = async () => { if (chat) await api.stopGeneration(chat.id); };
  const swipe = async (messageId: number, index: number) => {
    const updated = await api.selectSwipe(messageId, index);
    setMessages((current) => current.map((message) => message.id === updated.id ? updated : message));
    if (chat) {
      void refreshFrameContext(chat.id);
    }
  };
  const loadOlder = async () => {
    if (!chat || !messages.length || messages[0].seq === 0) return;
    const older = await api.listMessages(chat.id, messages[0].seq, 30);
    if (!older.length) return;
    setMessages((current) => {
      const seen = new Set(current.map((m) => m.id));
      const fresh = older.filter((m) => !seen.has(m.id));
      return fresh.length ? [...fresh, ...current] : current;
    });
  };
  const fork = async () => {
    if (!chat) return;
    try { const created = await api.forkChat(chat.id); await refreshChats(chat.cardId); await openChat(created); setNotice('分支已创建，完整历史已复制'); }
    catch (error) { setNotice(String(error)); }
  };
  keyStateRef.current = { chat, busy, immersed, fork: () => void fork() };
  const editMessage = async (messageId: number, content: string) => {
    const updated = await api.updateMessageContent(messageId, content);
    setMessages((current) => current.map((message) => message.id === updated.id ? updated : message));
    setNotice('楼层正文已保存');
  };
  const editMessageAndRecompute = async (messageId: number, content: string) => {
    if (!chat) return;
    try {
      const updated = await api.editMessageAndRecompute(chat.id, messageId, content, profileId);
      const nextMessages = await api.listMessages(chat.id);
      setMessages(nextMessages.length ? nextMessages : (current) => current.map((message) => message.id === updated.id ? updated : message));
      api.getMemory(chat.id)
        .then((memory) => setMemoryOptions(memory.options?.items ?? []))
        .catch(() => {});
      setNotice('楼层正文与状态已重算');
    } catch (error) {
      setNotice(String(error));
      throw error;
    }
  };
  const deleteAfter = async (seq: number) => {
    if (!chat) return;
    const confirmed = await confirm({
      title: '删除后续楼层',
      message: `删除第 ${seq} 楼之后的全部楼层？此操作不可撤销。`,
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    try {
      await api.deleteAfter(chat.id, seq);
      await Promise.all([
        reloadMessages(),
        refreshChats(chat.cardId),
        api.listIllustrations(chat.id).then(setIllustrations).catch(() => undefined),
        refreshFrameContext(chat.id),
      ]);
      setNotice(`已截断到第 ${seq} 楼`);
    } catch (error) { setNotice(String(error)); }
  };
  const forkFrom = async (seq: number) => {
    if (!chat) return;
    const confirmed = await confirm({
      title: '创建分支',
      message: `从第 ${seq} 楼创建分支？历史将复制到该楼。`,
      confirmLabel: '创建分支',
      tone: 'default',
    });
    if (!confirmed) return;
    try {
      const created = await api.forkChat(chat.id, seq);
      await refreshChats(chat.cardId);
      await openChat(created);
      setNotice('分支已创建，所选楼层之前的历史已复制');
    } catch (error) { setNotice(String(error)); }
  };
  const loadOlderUpTo = async (seq: number) => {
    if (!chat) return;
    let current = messages;
    while (!current.some((message) => message.seq === seq)) {
      const firstSeq = current[0]?.seq;
      if (firstSeq === undefined || firstSeq === 0) break;
      const older = await api.listMessages(chat.id, firstSeq, 30);
      if (!older.length) break;
      current = [...older, ...current];
      setMessages(current);
    }
  };
  const exportChat = async () => {
    if (!chat) return;
    const path = await save({ defaultPath: `${chat.title.replace(/[\\/:*?"<>|]/g, '_')}.jsonl`, filters: [{ name: 'SillyTavern JSONL', extensions: ['jsonl'] }] });
    if (path) { await api.exportChat(chat.id, path); setNotice('对话已导出'); }
  };
  const exportNovel = async () => {
    if (!chat) return;
    const path = await save({ defaultPath: `${chat.title.replace(/[\\/:*?"<>|]/g, '_')}.epub`, filters: [{ name: 'EPUB 小说', extensions: ['epub'] }] });
    if (!path) return;
    try { const floors = await api.exportNovel(chat.id, path, chat.title); setNotice(`小说已导出（${floors} 个章节）`); }
    catch (error) { setNotice(`小说导出失败：${String(error)}`); }
  };
  const saveVariables = async (messageId: number, variables: string | null) => {
    await api.updateVariables(messageId, variables);
    setMessages((current) => current.map((message) => message.id === messageId ? { ...message, variables } : message));
  };
  const illustrate = async (messageId: number) => {
    if (!chat) return;
    try {
      setNotice('正在生成楼层插图…');
      const record = await api.generateIllustration(chat.id, messageId, undefined, profileId || undefined);
      setIllustrations((current) => [...current.map((item) => item.messageId === messageId ? { ...item, selected: false } : item), record]);
      setNotice('插图已生成，随正文保存在本地');
    } catch (error) {
      setNotice(`配图失败：${String(error)}`);
    }
  };
  const removeIllustration = async (_messageId: number, id: string) => {
    if (!chat) return;
    await api.deleteIllustration(chat.id, id);
    setIllustrations(await api.listIllustrations(chat.id));
    setNotice('插图已删除');
  };
  const chooseIllustration = async (_messageId: number, id: string) => {
    if (!chat) return;
    await api.selectIllustration(chat.id, id);
    setIllustrations(await api.listIllustrations(chat.id));
  };
  const redrawIllustration = async (_messageId: number, id: string, prompt: string) => {
    if (!chat) return;
    try {
      setNotice('正在按新提示词重画…');
      await api.redrawIllustration(chat.id, id, prompt);
      setIllustrations(await api.listIllustrations(chat.id));
      setNotice('插图已重画并新增版本');
    } catch (error) {
      setNotice(`重画失败：${String(error)}`);
    }
  };
  const rerollIllustration = async (_messageId: number, id: string) => {
    if (!chat) return;
    try {
      setNotice('正在换种子重抽插图…');
      await api.rerollIllustration(chat.id, id);
      setIllustrations(await api.listIllustrations(chat.id));
      setNotice('已换种子重抽并新增版本');
    } catch (error) {
      setNotice(`重抽失败：${String(error)}`);
    }
  };
  const reviewMessage = async (messageId: number) => {
    if (!chat) return;
    if (typeof api.getReview === 'function') {
      const existing = await api.getReview(chat.id, messageId).catch(() => null);
      if (existing) { setReviewRecord(existing); return; }
    }
    if (!profileId) { setSettingsOpen(true); return; }
    try { setNotice('正在评审正文…'); const record = await api.reviewMessage(chat.id, messageId, profileId, false); setReviewRecord(record); setNotice(''); }
    catch (error) { setNotice("评审失败：" + String(error)); }
  };
  const rerunReview = async () => {
    if (!reviewRecord) return;
    if (!profileId) { setSettingsOpen(true); return; }
    try {
      setNotice('正在重新评审正文…');
      const record = await api.reviewMessage(reviewRecord.chatId, reviewRecord.messageId, profileId, false);
      setReviewRecord(record);
      setNotice('');
    } catch (error) {
      setNotice('重新评审失败：' + String(error));
    }
  };
  const rewriteReview = async (feedback: string) => {
    if (!reviewRecord) return;
    const targetId = reviewRecord.messageId;
    setReviewRecord(null);
    await runGeneration(undefined, targetId, `【上轮评审问题，请本次重写一并解决】\n${feedback}`);
  };
  const applyReview = async (text: string) => {
    if (!reviewRecord) return;
    const updated = await api.updateMessageContent(reviewRecord.messageId, text);
    setMessages((current) => current.map((message) => message.id === updated.id ? updated : message));
    setReviewRecord(null); setNotice('评审修订已应用到楼层');
  };
  const restoreReview = async () => {
    if (!reviewRecord) return;
    const updated = await api.restoreReview(reviewRecord.chatId, reviewRecord.messageId);
    setMessages((current) => current.map((message) => message.id === updated.id ? updated : message));
    setReviewRecord(null); setNotice('已恢复评审前原文');
  };

  return <>
    {isMobile ? (
      <div className="mobile-shell">
        {mobileRoute === 'library' ? (
          <MobileLibrary
            cards={cards}
            covers={covers}
            recentChats={recentChats}
            selectedCardId={selectedCard?.id ?? null}
            worldbooksRevision={worldbooksRevision}
            onOpenCard={(target) => {
              void (async () => {
                setSelectedCard(target);
                setMobileRoute('chat');
                const nextChats = await api.listChats(target.id);
                setChats(nextChats);
                const activeChat = nextChats[0] ?? await api.createChat(target.id);
                if (!nextChats.length) setChats([activeChat]);
                await openChat(activeChat);
              })().catch((reason) => setNotice(String(reason)));
            }}
            onSelectChat={(target) => {
              void openChat(target).then(() => setMobileRoute('chat'));
            }}
            onNewChat={(target) => {
              void selectCard(target).then(() => newChat()).then(() => setMobileRoute('chat'));
            }}
            onOpenWorkbench={(target) => {
              setSelectedCard(target);
              setWorkbenchId(target.id);
            }}
            onImport={() => void importCard()}
            onEditCard={(target) => {
              setSelectedCard(target);
              setCardStudioId(target.id);
              void selectCard(target);
            }}
            onDeleteCard={(target) => void deleteCard(target)}
            onOpenWorldbook={(bookName) => openWorldbooks(bookName)}
            onOpenSettings={(initialTab) => openSettings(initialTab ?? null)}
            notify={setNotice}
          />
        ) : (
          <div
            className="mobile-chat-screen"
            onTouchStart={(ev) => {
              const t = ev.touches[0];
              if (t && t.clientX >= window.innerWidth - 28) {
                (ev.currentTarget as HTMLElement & { __edgeStart?: { x: number; y: number } }).__edgeStart = { x: t.clientX, y: t.clientY };
              }
            }}
            onTouchEnd={(ev) => {
              const el = ev.currentTarget as HTMLElement & { __edgeStart?: { x: number; y: number } };
              const s = el.__edgeStart;
              el.__edgeStart = undefined;
              const t = ev.changedTouches[0];
              if (s && t && t.clientX - s.x <= -56 && Math.abs(t.clientY - s.y) < 40) {
                setMobileChatMenuOpen(false);
                setStageTab('session');
                setStageOpen(true);
              }
            }}
          >
            <header className="mobile-appbar">
              <button
                type="button"
                className="icon-button"
                aria-label="返回角色卡库"
                onClick={() => { setMobileChatMenuOpen(false); setMobileInspectorOpen(false); setStageOpen(false); setMobileRoute('library'); }}
              >
                <ChevronLeft size={20} />
              </button>
              <span className="mobile-chat-title">{card?.name || selectedCard?.name || '对话'}</span>
              <div className="mobile-appbar-actions">
                <button
                  type="button"
                  className={`icon-button${stageOpen ? ' active' : ''}`}
                  aria-label="舞台"
                  onClick={() => { setMobileChatMenuOpen(false); setStageTab('session'); setStageOpen(true); }}
                >
                  <Database size={18} />
                </button>
                <button
                  type="button"
                  className="icon-button"
                  aria-label="更多"
                  onClick={() => setMobileChatMenuOpen((value) => !value)}
                >
                  <MoreVertical size={18} />
                </button>
              </div>
              {mobileChatMenuOpen && (
                <>
                  <div className="mobile-menu-backdrop" onClick={() => setMobileChatMenuOpen(false)} />
                  <div className="mobile-chat-menu" role="menu">
                    <button type="button" onClick={() => { setMobileChatMenuOpen(false); setMobileInspectorOpen(true); }}>变量与表格</button>
                    {selectedCard && (
                      <button type="button" onClick={() => { setMobileChatMenuOpen(false); setCardStudioId(selectedCard.id); }}>卡级设置</button>
                    )}
                    <hr />
                    <button type="button" onClick={() => { setMobileChatMenuOpen(false); setSearchOpen(true); }}>搜索正文</button>
                    <button type="button" onClick={() => { setMobileChatMenuOpen(false); setGalleryOpen(true); }}>插图库</button>
                    <button type="button" onClick={() => { setMobileChatMenuOpen(false); changeReading({ ...reading, layout: reading.layout === 'novel' ? 'bubble' : 'novel' }); }}>{reading.layout === 'novel' ? '切换气泡排版' : '切换小说排版'}</button>
                    <button type="button" onClick={() => { setMobileChatMenuOpen(false); setImmersed((value) => !value); }}>{immersed ? '退出阅读模式' : '阅读模式'}</button>
                    {uiPlugins.length > 0 && (
                      <button type="button" onClick={() => { setMobileChatMenuOpen(false); setPluginSheetOpen(true); }}>插件面板</button>
                    )}
                    <hr />
                    <button type="button" onClick={() => { setMobileChatMenuOpen(false); void fork(); }}>创建分支</button>
                    <button type="button" onClick={() => { setMobileChatMenuOpen(false); void exportChat(); }}>导出对话</button>
                    <hr />
                    <button type="button" onClick={() => { setMobileChatMenuOpen(false); setSettingsOpen(true); }}>全局设置</button>
                  </div>
                </>
              )}
            </header>
            <div className="mobile-chat-body">
              <ChatView chat={chat} card={card} messages={messages} profiles={profiles} profileId={profileId} onProfileChange={chooseProfile}
                generation={generation} busy={busy} regeneratingId={regeneratingId} onSend={(text) => runGeneration(text)} onStop={stop}
                onRegenerate={(id) => runGeneration(undefined, id)} onSwipe={swipe} onLoadOlder={loadOlder} onFork={fork} onExport={exportChat} onExportNovel={exportNovel}
                onOpenSettings={() => setSettingsOpen(true)} settingsOpen={settingsOpen} onSearch={(query) => chat ? api.searchMessages(chat.id, query) : Promise.resolve([])}
                onOpenWorkbench={() => selectedCard && setWorkbenchId(selectedCard.id)} onOpenStory={() => setStoryOpen(true)} onOpenDice={() => setDiceOpen(true)} onReview={(id) => void reviewMessage(id)}
                onDebug={(id) => setDebugMessageId(id)} onEditMessage={editMessage} onEditMessageAndRecompute={editMessageAndRecompute} onDeleteAfter={deleteAfter} onForkFrom={forkFrom}
                onLoadOlderUpTo={loadOlderUpTo} memoryOptions={memoryOptions} illustrations={illustrations} onIllustrate={illustrate} onRedrawIllustration={redrawIllustration} onRerollIllustration={rerollIllustration} onDeleteIllustration={removeIllustration} onSelectIllustration={chooseIllustration} pluginDraft={pluginDraft} onPluginDraftConsumed={() => setPluginDraft(null)} externalDiceOutcome={externalDiceOutcome} onExternalDiceOutcomeConsumed={() => setExternalDiceOutcome(null)} reading={reading} onReadingChange={changeReading} onOpenPlugins={() => setPluginSheetOpen(true)} bookmarkedIds={bookmarkedIds} onToggleBookmark={toggleBookmark} onInspectTurn={() => { setStageTab('turn'); setStageOpen(true); }} immersed={immersed} onToggleImmersed={() => setImmersed((value) => !value)}
                galleryOpen={galleryOpen} onGalleryClose={() => setGalleryOpen(false)} searchOpen={searchOpen} onSearchClose={() => setSearchOpen(false)}
                frameContext={frameContext}
                scriptOverlayVisible={!settingsOpen && !mobileInspectorOpen && !cardStudioId && !workbenchId && !storyOpen && !diceOpen && !pluginSheetOpen && !reviewRecord && debugMessageId === null && !worldbookOpen && !openingPicker}
                onFrameSend={(text, trigger) => {
                  if (trigger) {
                    if (!busy) void runGeneration(text);
                  } else {
                    setPluginDraft({ id: Date.now(), text });
                  }
                }}
                onFrameInput={(text) => setPluginDraft({ id: Date.now(), text })}
                onFrameTrigger={() => {
                  const last = [...messages].reverse().find((m) => m.role === 'assistant');
                  if (!busy && last) void runGeneration(undefined, last.id);
                }}
                onFrameSetMessage={(index, textValue, swipeIdx) => {
                  if (!chat || typeof api.frameSetMessage !== 'function') return;
                  void api.frameSetMessage(chat.id, index, textValue, swipeIdx)
                    .then(() => Promise.all([reloadMessages(), refreshFrameContext(chat.id)]))
                    .catch((reason) => setNotice(String(reason)));
                }}
                onFrameMutated={() => { void Promise.all([reloadMessages(), refreshFrameContext()]); }}
                notify={setNotice}
              />
            </div>
            {mobileInspectorOpen && (
              <div className="mobile-sheet-backdrop" onClick={() => setMobileInspectorOpen(false)}>
                <div className="mobile-bottom-sheet" onClick={(event) => event.stopPropagation()}>
                  <div className="mobile-sheet-handle" />
                  <Inspector chat={chat} card={card} messages={messages} generation={generation} profileId={profileId} onSaveVariables={saveVariables} onOpenCardStudio={() => { setMobileInspectorOpen(false); if (selectedCard) setCardStudioId(selectedCard.id); }} onOpenWorldbooks={() => { setMobileInspectorOpen(false); setWorldbookOpen(true); }} onCardUpdated={async () => { if (chat) setCard(await api.readCard(chat.cardId)); }} onDiceOutcome={(text) => setExternalDiceOutcome({ id: Date.now(), text })} />
                </div>
              </div>
            )}
          </div>
        )}
      </div>
    ) : (
    <div className={`app-shell ${immersed ? 'immersed' : ''}`}>
      <TopBar chat={chat} card={card} profiles={profiles} profileId={profileId} onProfileChange={chooseProfile}
        reading={reading} onReadingChange={changeReading} immersed={immersed} onToggleImmersed={() => setImmersed((value) => !value)}
        onOpenSettings={() => setSettingsOpen(true)} galleryOpen={galleryOpen} onToggleGallery={() => setGalleryOpen((value) => !value)}
        searchOpen={searchOpen} onToggleSearch={() => setSearchOpen((value) => !value)}
        onOpenWorkbench={() => selectedCard && setWorkbenchId(selectedCard.id)} onOpenStory={() => setStoryOpen(true)} onOpenDice={() => setDiceOpen(true)}
        hasUiPlugins={uiPlugins.length > 0} onOpenPlugins={() => setPluginSheetOpen(true)}
        onOpenCardSettings={() => setInspectorDialog('card')} onOpenPromptView={() => setInspectorDialog('prompt')} onOpenRunView={() => setInspectorDialog('run')}
        onFork={() => void fork()} onExport={exportChat} onExportNovel={exportNovel} />
      <div className="app-body">
      <Sidebar cards={cards} covers={covers} chats={chats} selectedCardId={selectedCard?.id ?? null} currentChatId={chat?.id ?? null}
        onSelectCard={(next) => void selectCard(next)} onSelectChat={(next) => void openChat(next)} onImport={importCard}
        onImportChat={importChat} onNewChat={() => void newChat()} onDeleteCard={(target) => void deleteCard(target)}
        onOpenSettings={() => setSettingsOpen(true)}
        onOpenWorldbooks={() => setWorldbookOpen(true)}
        onEditCard={(target) => { setSelectedCard(target); setCardStudioId(target.id); void selectCard(target); }}
        onChatsChanged={() => { if (selectedCard) void refreshChats(selectedCard.id); }}
        onCurrentChatDeleted={() => { setChat(null); setMessages([]); setGeneration(null); setIllustrations([]); }}
        notify={setNotice} />
      <ChatView chat={chat} card={card} messages={messages} profiles={profiles} profileId={profileId} onProfileChange={chooseProfile}
        generation={generation} busy={busy} regeneratingId={regeneratingId} onSend={(text) => runGeneration(text)} onStop={stop}
        onRegenerate={(id) => runGeneration(undefined, id)} onSwipe={swipe} onLoadOlder={loadOlder} onFork={fork} onExport={exportChat} onExportNovel={exportNovel}
        onOpenSettings={() => setSettingsOpen(true)} settingsOpen={settingsOpen} onSearch={(query) => chat ? api.searchMessages(chat.id, query) : Promise.resolve([])}
        onOpenWorkbench={() => selectedCard && setWorkbenchId(selectedCard.id)} onOpenStory={() => setStoryOpen(true)} onOpenDice={() => setDiceOpen(true)} onReview={(id) => void reviewMessage(id)}
        onDebug={(id) => setDebugMessageId(id)} onEditMessage={editMessage} onEditMessageAndRecompute={editMessageAndRecompute} onDeleteAfter={deleteAfter} onForkFrom={forkFrom}
        onLoadOlderUpTo={loadOlderUpTo} memoryOptions={memoryOptions} illustrations={illustrations} onIllustrate={illustrate} onRedrawIllustration={redrawIllustration} onRerollIllustration={rerollIllustration} onDeleteIllustration={removeIllustration} onSelectIllustration={chooseIllustration} pluginDraft={pluginDraft} onPluginDraftConsumed={() => setPluginDraft(null)} externalDiceOutcome={externalDiceOutcome} onExternalDiceOutcomeConsumed={() => setExternalDiceOutcome(null)} reading={reading} onReadingChange={changeReading} immersed={immersed} onToggleImmersed={() => setImmersed((value) => !value)}
        galleryOpen={galleryOpen} onGalleryClose={() => setGalleryOpen(false)} searchOpen={searchOpen} onSearchClose={() => setSearchOpen(false)}
        frameContext={frameContext}
        scriptOverlayVisible={!settingsOpen && !cardStudioId && !workbenchId && !storyOpen && !diceOpen && !pluginSheetOpen && !reviewRecord && debugMessageId === null && !worldbookOpen && !openingPicker}
        onFrameSend={(text, trigger) => {
          if (trigger) {
            if (!busy) void runGeneration(text);
          } else {
            setPluginDraft({ id: Date.now(), text });
          }
        }}
        onFrameInput={(text) => setPluginDraft({ id: Date.now(), text })}
        onFrameTrigger={() => {
          const last = [...messages].reverse().find((m) => m.role === 'assistant');
          if (!busy && last) void runGeneration(undefined, last.id);
        }}
        onFrameSetMessage={(index, textValue, swipeIdx) => {
          if (!chat || typeof api.frameSetMessage !== 'function') return;
          void api.frameSetMessage(chat.id, index, textValue, swipeIdx)
            .then(() => Promise.all([reloadMessages(), refreshFrameContext(chat.id)]))
            .catch((reason) => setNotice(String(reason)));
        }}
        onFrameMutated={() => { void Promise.all([reloadMessages(), refreshFrameContext()]); }}
        notify={setNotice}
      />
      <Inspector chat={chat} card={card} messages={messages} generation={generation} profileId={profileId} onSaveVariables={saveVariables} onOpenCardStudio={() => selectedCard && setCardStudioId(selectedCard.id)} onOpenWorldbooks={() => setWorldbookOpen(true)} onCardUpdated={async () => { if (chat) setCard(await api.readCard(chat.cardId)); }} onDiceOutcome={(text) => setExternalDiceOutcome({ id: Date.now(), text })} />
      {inspectorDialog && chat && <Inspector dialogView={inspectorDialog} onCloseDialog={() => setInspectorDialog(null)} chat={chat} card={card} messages={messages} generation={generation} profileId={profileId} onSaveVariables={saveVariables} onOpenCardStudio={() => { setInspectorDialog(null); if (selectedCard) setCardStudioId(selectedCard.id); }} onOpenWorldbooks={() => { setInspectorDialog(null); setWorldbookOpen(true); }} />}
      </div>
    </div>
    )}
    {!isMobile && <WindowGrips />}
    <MobilePluginBridge />
    <StageDrawer
      open={stageOpen}
      initialTab={stageTab}
      chat={chat}
      card={card}
      messages={messages}
      generation={generation}
      profiles={profiles}
      profileId={profileId}
      onProfileChange={chooseProfile}
      readingLayout={reading.layout ?? 'bubble'}
      onReadingLayoutChange={(layout) => changeReading({ ...reading, layout })}
      memoryOptions={memoryOptions}
      bookmarks={bookmarks}
      onJumpToMessage={(messageId) => {
        const el = document.getElementById(`message-${messageId}`);
        el?.scrollIntoView({ behavior: 'smooth', block: 'center' });
      }}
      onRemoveBookmark={(messageId) => {
        if (!chat) return;
        setBookmarks((cur) => {
          const next = cur.filter((b) => b.messageId !== messageId);
          saveBookmarks(chat.id, next);
          return next;
        });
      }}
      onSaveVariables={saveVariables}
      onOpenCardStudio={() => { if (selectedCard) setCardStudioId(selectedCard.id); }}
      onOpenWorldbooks={() => setWorldbookOpen(true)}
      onOpenStory={() => setStoryOpen(true)}
      onOpenDice={() => setDiceOpen(true)}
      onOpenSearch={() => setSearchOpen(true)}
      onOpenGallery={() => setGalleryOpen(true)}
      onOpenPlugins={() => setPluginSheetOpen(true)}
      onOpenSettings={() => setSettingsOpen(true)}
      onFork={() => void fork()}
      onExportChat={() => void exportChat()}
      onExportNovel={() => void exportNovel()}
      onCardUpdated={async () => { if (chat) setCard(await api.readCard(chat.cardId)); }}
      onDiceOutcome={(text) => setExternalDiceOutcome({ id: Date.now(), text })}
      onFillDraft={(text) => setPluginDraft({ id: Date.now(), text })}
      onClose={() => setStageOpen(false)}
      notify={setNotice}
    />
    <PluginSheet open={pluginSheetOpen} chatId={chat?.id ?? null} profileId={profileId} plugins={uiPlugins} onClose={() => setPluginSheetOpen(false)} />
    <Workbench open={Boolean(workbenchId)} cardId={workbenchId} cards={cards} profiles={profiles} onClose={() => setWorkbenchId(null)} notify={setNotice} onSaved={async () => { if (workbenchId) setCard(await api.readCard(workbenchId)); await refreshFrameContext(); }} />
    <StoryPanel open={storyOpen} chatId={chat?.id ?? null} onClose={() => setStoryOpen(false)} notify={setNotice} />
    <DicePanel
      open={diceOpen}
      chatId={chat?.id ?? null}
      onClose={() => setDiceOpen(false)}
      notify={setNotice}
      bodyOptions={memoryOptions}
      onFillDraft={(text) => {
        setPluginDraft({ id: Date.now(), text });
        setDiceOpen(false);
        setNotice(`已把「${text}」填进输入框`);
      }}
    />
    <DebugDialog open={debugMessageId !== null} chatId={chat?.id ?? null} messageId={debugMessageId} profileId={profileId} onClose={() => setDebugMessageId(null)} onApplied={reloadMessages} notify={setNotice} />
    <SettingsCenter open={settingsOpen} initialTab={settingsInitialTab} profiles={profiles} chatId={chat?.id ?? null} profileId={profileId} onProfileChange={chooseProfile} onClose={() => { setSettingsOpen(false); setSettingsInitialTab(null); void loadReading(); void refreshUiPlugins(); }} notify={setNotice} onChatRestored={() => {
      if (chat) void openChat(chat);
    }} onProfilesChanged={() => {
      void api.listProfiles().then((next) => { setProfiles(next); setProfileId((current) => next.some((item) => item.id === current) ? current : next[0]?.id ?? ''); }).catch((error) => setNotice(String(error)));
    }} onSavedProfile={(profile) => {
      setProfiles((current) => [profile, ...current.filter((item) => item.id !== profile.id)]); chooseProfile(profile.id);
    }} />
    <CardStudio open={Boolean(cardStudioId)} cardId={cardStudioId} defaultProfileId={profileId} onClose={() => setCardStudioId(null)} notify={setNotice}
      onOpenWorldbooks={() => { setCardStudioId(null); setWorldbookOpen(true); }}
      onOpenWorkbench={() => { const id = cardStudioId; setCardStudioId(null); if (id) setWorkbenchId(id); }}
      onChanged={(summary) => setCards((current) => current.map((item) => item.id === summary.id ? summary : item))}
      onReload={async () => { if (cardStudioId) setCard(await api.readCard(cardStudioId)); }} />
    <WorldbookLibrary
      open={worldbookOpen}
      initialBookName={worldbookInitialName}
      onBooksChanged={() => setWorldbooksRevision((v) => v + 1)}
      onClose={() => { setWorldbookOpen(false); setWorldbookInitialName(null); }}
      notify={setNotice}
    />
    {openingPicker && card && (() => {
      const openings = [{ id: 'primary', text: card.firstMes }, ...card.alternateGreetings.map((text, index) => ({ id: `alternate:${index}`, text }))].filter((item) => item.text.trim());
      const previewing = previewOpeningIndex !== null ? openings[previewOpeningIndex] : null;
      return (
        <div className="modal-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) { setPreviewOpeningIndex(null); setOpeningPicker(false); } }}>
          <section className="opening-dialog">
            <header>
              <div>
                <h2>{previewing ? `开场白 ${previewOpeningIndex! + 1} / 共 ${openings.length}` : '选择开场白'}</h2>
              </div>
              <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
                {previewing && (
                  <>
                    <button type="button" className="secondary" onClick={() => setPreviewOpeningIndex(null)}>返回列表</button>
                    <button type="button" className="primary" onClick={() => void createChat(previewing.id)}>用这张开局</button>
                  </>
                )}
                <button className="icon-button" onClick={() => { setPreviewOpeningIndex(null); setOpeningPicker(false); }}><X size={18} /></button>
              </div>
            </header>
            {previewing ? (
              <div className="opening-preview-body">
                <MessageContent
                  readOnly
                  card={card}
                  message={{ id: 0, chatId: '', seq: 0, role: 'opening', content: previewing.text, createdAt: 0, variables: null, swipes: null, swipeId: 0 }}
                  maxSeq={0}
                  content={previewing.text}
                />
              </div>
            ) : (
              <div className="opening-list">
                {openings.map((opening, index) => (
                  <div key={opening.id} className="opening-card-row">
                    <button type="button" className="opening-pick-btn" onClick={() => void createChat(opening.id)}>
                      <span>{index === 0 ? '主开场' : `备选 ${index}`}</span>
                      <p>{opening.text.slice(0, 240)}</p>
                    </button>
                    <button type="button" className="secondary" onClick={() => setPreviewOpeningIndex(index)}>预览全文</button>
                  </div>
                ))}
              </div>
            )}
          </section>
        </div>
      );
    })()}
    <ReviewDialog
      open={Boolean(reviewRecord)}
      record={reviewRecord}
      isLastFloor={Boolean(reviewRecord && messages.at(-1)?.id === reviewRecord.messageId)}
      onClose={() => setReviewRecord(null)}
      onApply={applyReview}
      onRestore={restoreReview}
      onRewrite={rewriteReview}
      onRerun={rerunReview}
    />
    {notice && <div className="toast"><span>{notice}</span><button onClick={() => setNotice('')}><X size={15} /></button></div>}
  </>;
}
