import { invoke as tauriInvoke } from '@tauri-apps/api/core';
import { listen } from '@tauri-apps/api/event';
import { isBrowserPreview, previewInvoke } from './previewMock';

/** 本机 web 桥模式：桌面端进程在跑，页面由它提供服务，命令走 HTTP、事件走 SSE。 */
export function isWebBridge(): boolean {
  if (typeof window === 'undefined') return false;
  return Boolean((window as unknown as { __PARINK_WEB__?: boolean }).__PARINK_WEB__);
}

function webToken(): string {
  const fromQuery = new URLSearchParams(window.location.search).get('token');
  if (fromQuery) return fromQuery;
  // 页面由 web 桥注入的令牌：直接打开 http://127.0.0.1:port/ 也能用。
  return (window as unknown as { __PARINK_TOKEN__?: string }).__PARINK_TOKEN__ ?? '';
}

let bridgeEvents: EventSource | null = null;
const bridgeSubscribers = new Map<string, Set<(payload: unknown) => void>>();

function ensureBridgeEvents() {
  if (bridgeEvents || typeof EventSource === 'undefined') return;
  const token = webToken();
  bridgeEvents = new EventSource(`/api/events${token ? `?token=${encodeURIComponent(token)}` : ''}`);
  bridgeEvents.onmessage = (message) => {
    try {
      const frame = JSON.parse(message.data) as { event: string; payload: unknown };
      bridgeSubscribers.get(frame.event)?.forEach((callback) => {
        callback(frame.payload);
      });
    } catch {
      /* 忽略无法解析的心跳/坏帧 */
    }
  };
}

function subscribe(event: string, callback: (payload: unknown) => void): Promise<() => void> {
  ensureBridgeEvents();
  const existing = bridgeSubscribers.get(event) ?? new Set<(payload: unknown) => void>();
  existing.add(callback);
  bridgeSubscribers.set(event, existing);
  return Promise.resolve(() => existing.delete(callback));
}

async function webInvoke<T>(cmd: string, args?: Record<string, unknown>): Promise<T> {
  const token = webToken();
  const query = token ? `?token=${encodeURIComponent(token)}` : '';
  const response = await fetch(`/api/invoke${query}`, {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      ...(token ? { authorization: `Bearer ${token}` } : {}),
    },
    body: JSON.stringify({ cmd, args: args ?? null }),
  });
  const payload = (await response.json()) as { ok?: boolean; data?: T; error?: string };
  if (!payload.ok) throw new Error(payload.error ?? `命令 ${cmd} 失败`);
  return payload.data as T;
}

const LOG_SELF_COMMANDS = new Set([
  'get_log_config',
  'save_log_config',
  'query_runtime_logs',
  'get_runtime_log_detail',
  'get_trace_logs',
  'clear_runtime_logs',
  'export_runtime_logs',
  'report_frontend_log',
]);

async function invoke<T>(cmd: string, args?: Record<string, unknown>): Promise<T> {
  if (isBrowserPreview()) return previewInvoke<T>(cmd, args);
  // 本机 web 桥：浏览器拿不到 Tauri 内核，但桌面端进程在跑，命令走 HTTP 转发。
  if (isWebBridge()) return webInvoke<T>(cmd, args);
  const started = performance.now();
  try {
    return await (args === undefined ? tauriInvoke<T>(cmd) : tauriInvoke<T>(cmd, args));
  } catch (reason) {
    if (!LOG_SELF_COMMANDS.has(cmd)) {
      const durationMs = Math.round(performance.now() - started);
      let inputText: string | undefined;
      try {
        if (args) inputText = JSON.stringify(args).slice(0, 4096);
      } catch { /* ignore serialization errors */ }
      void tauriInvoke('report_frontend_log', {
        payload: {
          category: 'ipc',
          level: 'error',
          action: `ipc.${cmd}`,
          summary: `命令 ${cmd} 失败`,
          durationMs,
          inputText,
          errorMessage: String(reason),
        },
      }).catch(() => {});
    }
    throw reason;
  }
}
import type {
  AcuDiceState, CardProfile, CardSettings, CardSummary, CharacterCard, ChatMemory, ChatSummary, DebugReport,
  DiceCheck, DiceOpposed, DiceResult, DiceStat, DiffLine, DocumentSummary, ExportReport,
  BackupPreview, ExportSelection, FrameContext, FrameRuntime, GalleryGroup, GenerationEvent, Illustration, ImagePreset, Inventory,
  Message, ModelProfile, PanelNode, PlotThread, PluginSourcePreview, Preset, PresetListEntry, PromptPreview, ReviewRecord,
  RollbackSnapshotSummary, Sampling, Sheet, SheetExport, SheetListEntry, StoryState, TableData, UsageSummary,
  WebSearchConfig, WebSearchConfigPayload, WorkbenchExternalDraft, WorkbenchResult, WorkbenchTrialResult, WorldbookBinding, WorldbookDetail,
  WorldbookSummary, WorldbookUsage, WritingSkill, SheetRefillResult,
  PresetProfile, PresetWorkbenchState, SheetWorkbenchDraft, WorldbookProfile, WorldbookWorkbenchState,
  RuntimeLogConfig, RuntimeLogEntry, RuntimeLogPage, RuntimeLogQuery, RuntimeLogSummary,
} from '../types';

export const api = {
  listCards: () => invoke<CardSummary[]>('list_cards'),
  importCard: (raw: unknown) => invoke<CardSummary>('import_card', { raw }),
  importCardFile: (path: string) => invoke<CardSummary>('import_card_file', { path }),
  cardCover: (id: string) => invoke<string | null>('card_cover', { id }),
  testProfile: (profileId: string) => invoke<string>('test_profile', { profileId }),
  listProfileModels: (profileId: string, endpoint?: string, kind?: string, apiKey?: string) =>
    invoke<string[]>('list_profile_models', { profileId: profileId || null, endpoint: endpoint || null, kind: kind || null, apiKey: apiKey || null }),
  profileKeyPresent: (profileId: string) => invoke<boolean>('profile_key_present', { profileId }),
  saveImageKey: (key: string) => invoke<void>('save_image_key', { key }),
  saveImageServiceKey: (serviceId: string, key: string) => invoke<void>('save_image_service_key', { serviceId, key }),
  saveTtsServiceKey: (serviceId: string, key: string) => invoke<void>('save_tts_service_key', { serviceId, key }),
  mediaKeyPresent: (kind: 'image' | 'tts', serviceId: string) => invoke<boolean>('media_key_present', { kind, serviceId }),
  speakText: (text: string) => invoke<{ audio: string; format: string }>('speak_text', { text }),
  testMediaService: (kind: 'image' | 'tts', serviceId: string) => invoke<string>('test_media_service', { kind, serviceId }),
  importKeyFile: (path: string, password: string, profileId?: string) =>
    invoke<{ serviceCount: number; appliedText: boolean; keptExisting: boolean; message: string }>('import_key_file', { path, password, profileId }),
  exportApiBundle: (path: string, profileIds: string[]) =>
    invoke<{ services: number; bytes: number; message: string }>('export_api_bundle', { path, profileIds }),
  importApiBundle: (path: string, password?: string) =>
    invoke<{ services: number; models: number; keys: number; message: string }>('import_api_bundle', { path, password }),
  generateImage: (prompt: string) => invoke<DocumentSummary>('generate_image', { prompt }),
  imageData: (id: string) => invoke<string>('image_data', { id }),
  listIllustrations: (chatId: string) => invoke<Illustration[]>('list_illustrations', { chatId }),
  illustrationData: (chatId: string, id: string) => invoke<string>('illustration_data', { chatId, id }),
  generateIllustration: (chatId: string, messageId: number, prompt?: string, profileId?: string) => invoke<Illustration>('generate_illustration', { chatId, messageId, prompt, profileId }),
  redrawIllustration: (chatId: string, id: string, prompt?: string) => invoke<Illustration>('redraw_illustration', { chatId, id, prompt: prompt || null }),
  rerollIllustration: (chatId: string, id: string) => invoke<Illustration>('reroll_illustration', { chatId, id }),
  deleteIllustration: (chatId: string, id: string) => invoke<void>('delete_illustration', { chatId, id }),
  selectIllustration: (chatId: string, id: string) => invoke<Illustration>('select_illustration', { chatId, id }),
  deleteImage: (id: string) => invoke<void>('delete_image', { id }),
  readCard: (id: string) => invoke<CharacterCard>('read_card', { id }),
  deleteCard: (id: string) => invoke<void>('delete_card', { id }),
  listChats: (cardId: string) => invoke<ChatSummary[]>('list_chats', { cardId }),
  recentChats: () => invoke<ChatSummary[]>('recent_chats'),
  createChat: (cardId: string, openingId?: string) => invoke<ChatSummary>('create_chat', { cardId, openingId }),
  renameChat: (id: string, title: string) => invoke<void>('rename_chat', { id, title }),
  deleteChat: (id: string) => invoke<void>('delete_chat', { id }),
  listMessages: (chatId: string, before?: number, limit = 80) => invoke<Message[]>('list_messages', { chatId, before, limit }),
  listMessagesFrom: (chatId: string, from: number, limit: number) => invoke<Message[]>('list_messages', { chatId, from, limit }),
  searchMessages: (chatId: string, query: string) => invoke<Message[]>('search_messages', { chatId, query }),
  saveUserMessage: (chatId: string, text: string) => invoke<Message>('save_user_message', { chatId, text }),
  generate: (chatId: string, profileId: string, userMessageId?: number, replaceMessageId?: number, note?: string) =>
    invoke<Message>('generate', { request: { chatId, profileId, userMessageId, replaceMessageId, note } }),
  stopGeneration: (chatId: string) => invoke<boolean>('stop_generation', { chatId }),
  selectSwipe: (messageId: number, index: number) => invoke<Message>('select_swipe', { messageId, index }),
  updateVariables: (messageId: number, variables: string | null) => invoke<void>('update_variables', { messageId, variables }),
  forkChat: (chatId: string, throughSeq?: number) => invoke<ChatSummary>('fork_chat', { chatId, throughSeq }),
  exportChat: (chatId: string, path: string) => invoke<void>('export_chat', { chatId, path }),
  importChat: (cardId: string, path: string) => invoke<ChatSummary>('import_chat', { cardId, path }),
  listProfiles: () => invoke<ModelProfile[]>('list_profiles'),
  saveProfile: (profile: ModelProfile, apiKey?: string) => invoke<ModelProfile>('save_profile', { request: { profile, apiKey } }),
  deleteProfile: (id: string) => invoke<boolean>('delete_profile', { id }),
  previewPrompt: (chatId: string) => invoke<PromptPreview>('preview_prompt', { chatId }),
  renderFloors: (chatId: string, messageIds: number[]) => invoke<Record<string, string>>('render_floors', { chatId, messageIds }),

  workbenchProfile: (cardId: string) => invoke<CardProfile>('workbench_profile', { cardId }),
  workbenchInventory: (cardId: string) => invoke<Inventory>('workbench_inventory', { cardId }),
  workbenchSave: (cardId: string, profile: CardProfile) => invoke<CardProfile>('workbench_save', { cardId, profile }),
  workbenchRun: (cardId: string, profileId: string, step: string, request?: string, webSearch?: boolean) => invoke<WorkbenchResult>('workbench_run', { cardId, profileId, step, request, webSearch }),
  workbenchInit: (cardId: string, profileId: string, request?: string, force?: boolean, webSearch?: boolean) => invoke<WorkbenchResult>('workbench_init', { cardId, profileId, request, force, webSearch }),
  workbenchSheetRun: (args: { name?: string | null; profileId: string; refCardId?: string | null; refBookName?: string | null; request?: string }) =>
    invoke<SheetWorkbenchDraft>('workbench_sheet_run', args),
  workbenchSheetApply: (name: string, sheets: Sheet[], activate = true) =>
    invoke<string>('workbench_sheet_apply', { name, sheets, activate }),
  workbenchPresetProfile: (name: string) => invoke<PresetWorkbenchState>('workbench_preset_profile', { name }),
  workbenchPresetRun: (name: string, profileId: string, request?: string, webSearch?: boolean) => invoke<PresetWorkbenchState>('workbench_preset_run', { name, profileId, request, webSearch }),
  workbenchPresetSave: (name: string, profile: PresetProfile) => invoke<PresetWorkbenchState>('workbench_preset_save', { name, profile }),
  workbenchBookProfile: (name: string) => invoke<WorldbookWorkbenchState>('workbench_book_profile', { name }),
  workbenchBookRun: (name: string, profileId: string, request?: string, webSearch?: boolean) => invoke<WorldbookWorkbenchState>('workbench_book_run', { name, profileId, request, webSearch }),
  workbenchBookSave: (name: string, profile: WorldbookProfile) => invoke<WorldbookWorkbenchState>('workbench_book_save', { name, profile }),
  workbenchCreateFromSource: (kind: 'worldbook' | 'card', name: string, sourceText: string, profileId: string, request?: string, webSearch?: boolean) =>
    invoke<WorkbenchExternalDraft>('workbench_create_from_source', { kind, name, sourceText, profileId, request, webSearch }),
  workbenchTrialRun: (profileId: string, opts: { cardId?: string; cardRaw?: Record<string, unknown> | null; userInput?: string }) =>
    invoke<WorkbenchTrialResult>('workbench_trial_run', { profileId, cardId: opts.cardId, cardRaw: opts.cardRaw, userInput: opts.userInput }),
  storyGet: (chatId: string) => invoke<StoryState>('story_get', { chatId }),
  storySave: (chatId: string, story: StoryState) => invoke<StoryState>('story_save', { chatId, story }),
  diceCheck: (chatId: string, expression: string, dc: number, mode: string) => invoke<DiceCheck>('dice_check', { chatId, expression, dc, mode }),
  diceOpposed: (chatId: string, left: string, right: string, dc: number, mode: string) => invoke<DiceOpposed>('dice_opposed', { chatId, left, right, dc, mode }),
  diceStats: (chatId: string) => invoke<DiceStat[]>('dice_stats', { chatId }),
  acuDiceState: (chatId: string) => invoke<AcuDiceState>('acu_dice_state', { chatId }),
  acuDiceCall: (chatId: string, method: string, args?: Record<string, unknown>) =>
    invoke<unknown>('acu_dice_call', { chatId, method, args: args ?? {} }),
  getReview: (chatId: string, messageId: number) => invoke<ReviewRecord | null>('get_review', { chatId, messageId }),
  reviewMessage: (chatId: string, messageId: number, profileId: string, applyEdits: boolean) => invoke<ReviewRecord>('review_message', { chatId, messageId, profileId, applyEdits }),
  restoreReview: (chatId: string, messageId: number) => invoke<Message>('restore_review', { chatId, messageId }),
  textDiff: (before: string, after: string) => invoke<DiffLine[]>('text_diff', { before, after }),
  updateMessageContent: (messageId: number, content: string) => invoke<Message>('update_message_content', { messageId, content }),
  editMessageAndRecompute: (chatId: string, messageId: number, content: string, profileId: string) => invoke<Message>('edit_message_and_recompute', { chatId, messageId, content, profileId }),
  deleteAfter: (chatId: string, keepThroughSeq: number) => invoke<number>('delete_after', { chatId, keepThroughSeq }),
  listRollbackSnapshots: (chatId: string) => invoke<RollbackSnapshotSummary[]>('list_rollback_snapshots', { chatId }),
  restoreRollbackSnapshot: (chatId: string, snapshotId: string) => invoke<number>('restore_rollback_snapshot', { chatId, snapshotId }),
  exportNovel: (chatId: string, path: string, title?: string) => invoke<number>('export_novel', { chatId, path, title }),
  exportCard: (cardId: string, path: string) => invoke<void>('export_card', { cardId, path }),
  androidBackupProbe: (path: string) => invoke<{ marker: boolean; database: boolean; entries: number }>('android_backup_probe', { path }),
  importAndroidBackup: (path: string) => invoke<{ cards: number; chats: number; messages: number }>('import_android_backup', { path }),
  settingsBundle: () => invoke<Record<string, string>>('settings_bundle'),
  settingSet: (key: string, value: string | null) => invoke<void>('setting_set', { key, value }),

  listPresets: () => invoke<PresetListEntry[]>('list_presets'),
  importPresetFile: (path: string) => invoke<PresetListEntry>('import_preset_file', { path }),
  presetDetail: (name: string) => invoke<Preset>('preset_detail', { name }),
  selectPreset: (name: string | null) => invoke<void>('select_preset', { name }),
  deletePreset: (name: string) => invoke<void>('delete_preset', { name }),
  togglePresetItem: (name: string, identifier: string, enabled: boolean) => invoke<Preset>('toggle_preset_item', { name, identifier, enabled }),
  movePresetItem: (name: string, identifier: string, delta: number) => invoke<Preset>('move_preset_item', { name, identifier, delta }),
  savePresetSampling: (name: string, sampling: Sampling) => invoke<Preset>('save_preset_sampling', { name, sampling }),
  savePresetRaw: (name: string, raw: unknown) => invoke<Preset>('save_preset_raw', { name, raw }),

  updateCardBook: (cardId: string, entries: unknown[], name?: string, scanDepth?: number, tokenBudget?: number, recursive?: boolean) =>
    invoke<CardSummary>('update_card_book', { cardId, entries, name, scanDepth, tokenBudget, recursive }),

  listWorldbooks: () => invoke<WorldbookSummary[]>('list_worldbooks'),
  readWorldbook: (name: string) => invoke<WorldbookDetail | null>('read_worldbook', { name }),
  writeWorldbook: (name: string, entries: unknown[]) =>
    invoke<WorldbookDetail>('write_worldbook', { name, entries }),
  deleteWorldbook: (name: string) => invoke<boolean>('delete_worldbook', { name }),
  getWorldbookBinding: (cardId: string) => invoke<WorldbookBinding>('get_worldbook_binding', { cardId }),
  setWorldbookBinding: (cardId: string, binding: WorldbookBinding) =>
    invoke<WorldbookBinding>('set_worldbook_binding', { cardId, binding }),
  worldbookUsage: (name: string) => invoke<WorldbookUsage>('worldbook_usage', { name }),
  updateCardFields: (cardId: string, fields: Record<string, string>) => invoke<CardSummary>('update_card_fields', { cardId, fields }),
  updateCardExtensions: (cardId: string, extensions: unknown) => invoke<CardSummary>('update_card_extensions', { cardId, extensions }),

  listSheets: () => invoke<SheetListEntry[]>('list_sheets'),
  importSheetsFile: (path: string) => invoke<SheetListEntry>('import_sheets_file', { path }),
  sheetDetail: (name: string) => invoke<Sheet[]>('sheet_detail', { name }),
  updateSheetExport: (template: string, sheet: string, exportConfig: SheetExport) =>
    invoke<Sheet[]>('update_sheet_export', { template, sheet, export: exportConfig }),
  updateSheetFrequency: (template: string, sheet: string, frequency: number) =>
    invoke<Sheet[]>('update_sheet_frequency', { template, sheet, frequency }),
  selectSheets: (name: string | null) => invoke<void>('select_sheets', { name }),
  deleteSheets: (name: string) => invoke<void>('delete_sheets', { name }),
  getMemory: (chatId: string) => invoke<ChatMemory>('get_memory', { chatId }),
  saveMemoryOptions: (chatId: string, items: string[]) =>
    invoke<ChatMemory>('save_memory_options', { chatId, items }),
  saveMemorySummary: (chatId: string, from: number, to: number, text: string) =>
    invoke<ChatMemory>('save_memory_summary', { chatId, from, to, text }),
  deleteMemorySummary: (chatId: string, from: number) => invoke<ChatMemory>('delete_memory_summary', { chatId, from }),
  rollDice: (chatId: string, expression: string) => invoke<DiceResult>('roll_dice', { chatId, expression }),
  diceLog: (chatId: string) => invoke<DiceResult[]>('dice_log', { chatId }),
  settleVariables: (chatId: string, profileId: string) => invoke<{ stat: unknown; changes?: string; messageId: number }>('settle_variables', { chatId, profileId }),
  getTableData: (chatId: string) => invoke<TableData>('get_table_data', { chatId }),
  saveTableData: (chatId: string, data: TableData) => invoke<ChatMemory>('save_table_data', { chatId, data }),
  runTableSql: (chatId: string, sql: string) => invoke<{ data: TableData; failures: string[]; changed: number }>('run_table_sql', { chatId, sql }),

  listStyles: () => invoke<DocumentSummary[]>('list_styles'),
  listImageStyles: () => invoke<ImagePreset[]>('list_image_styles'),
  saveStyle: (name: string, data: unknown) => invoke<void>('save_style', { name, data }),
  deleteStyle: (name: string) => invoke<void>('delete_style', { name }),
  listPlugins: () => invoke<DocumentSummary[]>('list_plugins'),
  savePlugin: (name: string, data: unknown) => invoke<void>('save_plugin', { name, data }),
  readPlugin: (name: string) => invoke<string>('read_plugin', { name }),
  runPlugin: (pluginId: string, event: string, payload: unknown, profileId?: string) => invoke<unknown>('plugin_run', { pluginId, event, payload, profileId }),
  pluginRequests: (id: string, requests: unknown[], policy: unknown, profileId?: string) => invoke<unknown>('plugin_requests', { id, requests, policy, profileId }),
  pluginResult: (id: string, result: string | null, error: string | null) =>
    invoke<void>('plugin_result', { id, result, error }),
  deletePlugin: (name: string) => invoke<void>('delete_plugin', { name }),
  listGallery: () => invoke<DocumentSummary[]>('list_gallery'),
  exportBackup: (path: string) => invoke<number>('export_backup', { path }),
  exportSelectedBundle: (selection: ExportSelection, path: string) =>
    invoke<ExportReport>('export_selected_bundle', { selection, path }),
  restoreBackup: (path: string) => invoke<void>('restore_backup', { path }),
  inspectBackup: (path: string) => invoke<BackupPreview>('inspect_backup', { path }),
  listWritingSkills: () => invoke<{ catalog: WritingSkill[]; enabled: string[] }>('list_writing_skills'),
  saveWritingSkills: (custom: WritingSkill[], enabled: string[]) => invoke<void>('save_writing_skills', { custom, enabled }),
  distillWritingSkill: (sample: string, request: string | null, stage: string, profileId: string) =>
    invoke<WritingSkill>('distill_writing_skill', { sample, request, stage, profileId }),
  listPlotThreads: (chatId: string) => invoke<PlotThread[]>('list_plot_threads', { chatId }),
  savePlotThreads: (chatId: string, items: PlotThread[]) => invoke<PlotThread[]>('save_plot_threads', { chatId, items }),
  embedTexts: (profileId: string, texts: string[]) => invoke<number[][]>('embed_texts', { profileId, texts }),
  rerankDocuments: (profileId: string, query: string, documents: string[], top?: number) =>
    invoke<[number, number][]>('rerank_documents', { profileId, query, documents, top: top ?? null }),
  runDebugger: (chatId: string, messageId: number | null, problem: string, profileId: string) =>
    invoke<DebugReport>('run_debugger', { chatId, messageId, problem, profileId }),
  applyDebuggerRegex: (chatId: string, regex: unknown) =>
    invoke<void>('apply_debugger_regex', { chatId, regex }),
  dataDirectory: () => invoke<string>('data_directory'),

  // ---- Round B 冻结契约（编排者维护，勿改）----
  cardSettingsGet: (cardId: string) => invoke<CardSettings>('card_settings_get', { cardId }),
  cardSettingsSave: (cardId: string, settings: CardSettings) =>
    invoke<CardSummary>('card_settings_save', { cardId, settings }),
  usageStats: (chatId?: string) => invoke<UsageSummary>('usage_stats', { chatId: chatId || null }),
  pluginSetEnabled: (name: string, enabled: boolean) =>
    invoke<DocumentSummary>('plugin_set_enabled', { name, enabled }),
  webSearchConfig: () => invoke<WebSearchConfig>('web_search_config'),
  webSearchSaveConfig: (request: WebSearchConfigPayload) =>
    invoke<WebSearchConfig>('web_search_save_config', { request }),
  webSearchTest: () => invoke<string>('web_search_test'),
  listAllIllustrations: () => invoke<GalleryGroup[]>('list_all_illustrations'),
  setCardCover: (cardId: string, imageId: string) => invoke<void>('set_card_cover', { cardId, imageId }),
  importCardCover: (cardId: string, path: string) => invoke<void>('import_card_cover', { cardId, path }),
  planTurn: (chatId: string, profileId: string, input: string) =>
    invoke<string>('plan_turn', { chatId, profileId, input }),
  updateTables: (chatId: string, profileId: string, messageId?: number | null) =>
    invoke<unknown>('update_tables', { chatId, profileId, messageId: messageId ?? null }),
  refillSheet: (chatId: string, sheet: string, profileId: string, messageId?: number | null, guidance?: string | null) =>
    invoke<SheetRefillResult>('refill_sheet', { chatId, sheet, profileId, messageId: messageId ?? null, guidance: guidance || null }),

  // ---- CardFrames / TavernHelper / 剧本库 ----
  frameRuntime: () => invoke<FrameRuntime>('frame_runtime'),
  frameContext: (chatId: string) => invoke<FrameContext>('frame_context', { chatId }),
  frameCall: (chatId: string, profileId: string, method: string, args?: Record<string, unknown>) =>
    invoke<unknown>('frame_call', { chatId, profileId, method, args: args ?? {} }),
  frameSetMessage: (chatId: string, index: number, content?: string, swipe?: number) =>
    invoke<Message | null>('frame_set_message', { chatId, index, content: content ?? null, swipe: swipe ?? null }),

  // ---- 插件面板、配置、命令与文件/URL 导入 ----
  listUiPlugins: () => invoke<DocumentSummary[]>('list_ui_plugins'),
  runPluginPanel: (id: string, chatId: string | null, action: string | null, values: Record<string, unknown>, profileId?: string) =>
    invoke<PanelNode[]>('run_plugin_panel', { id, chatId, action, values, profileId: profileId || null }),
  inspectPluginFile: (path: string) => invoke<PluginSourcePreview>('inspect_plugin_file', { path }),
  inspectPluginUrl: (url: string) => invoke<PluginSourcePreview>('inspect_plugin_url', { url }),
  readPluginConfig: (id: string) => invoke<import('../types').PluginConfigBundle>('read_plugin_config', { id }),
  savePluginConfig: (id: string, values: Record<string, unknown>) =>
    invoke<import('../types').PluginConfigBundle>('save_plugin_config', { id, values }),
  listPluginCommands: () => invoke<import('../types').PluginCommandSpec[]>('list_plugin_commands'),
  runPluginCommand: (command: string, args: string, chatId: string | null, profileId?: string) =>
    invoke<import('../types').PluginCommandResult>('run_plugin_command', { command, args, chatId, profileId: profileId || null }),
  pluginBeforeSend: (chatId: string, text: string, profileId?: string) =>
    invoke<import('../types').BeforeSendOutcome>('plugin_before_send', { chatId, text, profileId: profileId || null }),
  pluginNotifyChatOpen: (chatId: string, profileId?: string) =>
    invoke<void>('plugin_notify_chat_open', { chatId, profileId: profileId || null }),
  listPluginContributions: () =>
    invoke<import('../types').PluginContributionBundle[]>('list_plugin_contributions'),
  setPluginSlotEnabled: (pluginId: string, slot: string, enabled: boolean) =>
    invoke<string[]>('set_plugin_slot_enabled', { pluginId, slot, enabled }),
  runPluginAction: (params: {
    pluginId: string;
    actionId: string;
    surface: string;
    chatId?: string | null;
    message?: unknown;
    draft?: string | null;
    profileId?: string;
  }) =>
    invoke<unknown>('run_plugin_action', {
      pluginId: params.pluginId,
      actionId: params.actionId,
      surface: params.surface,
      chatId: params.chatId ?? null,
      message: params.message ?? null,
      draft: params.draft ?? null,
      profileId: params.profileId || null,
    }),

  // ---- 运行日志与诊断中心 ----
  getLogConfig: () => invoke<RuntimeLogConfig>('get_log_config'),
  saveLogConfig: (config: RuntimeLogConfig) => invoke<RuntimeLogConfig>('save_log_config', { config }),
  queryRuntimeLogs: (query?: RuntimeLogQuery) => invoke<RuntimeLogPage>('query_runtime_logs', { query: query ?? null }),
  getRuntimeLogDetail: (id: number) => invoke<RuntimeLogEntry | null>('get_runtime_log_detail', { id }),
  getTraceLogs: (traceId: string) => invoke<RuntimeLogEntry[]>('get_trace_logs', { traceId }),
  clearRuntimeLogs: (category?: string | null) => invoke<number>('clear_runtime_logs', { category: category ?? null }),
  exportRuntimeLogs: (path: string, query?: RuntimeLogQuery) => invoke<number>('export_runtime_logs', { path, query: query ?? null }),
};

export function onGeneration(callback: (event: GenerationEvent) => void) {
  if (isBrowserPreview()) return Promise.resolve(() => {});
  if (isWebBridge()) return subscribe('generation', (payload) => callback(payload as GenerationEvent));
  return listen<GenerationEvent>('generation', ({ payload }) => callback(payload));
}

export function onRuntimeLog(callback: (entry: RuntimeLogSummary) => void) {
  if (isBrowserPreview()) return Promise.resolve(() => {});
  if (isWebBridge()) return subscribe('parink:log', (payload) => callback(payload as RuntimeLogSummary));
  return listen<RuntimeLogSummary>('parink:log', ({ payload }) => callback(payload));
}

/** 插件提示事件（`plugin-notice`）；web 桥下同样走 SSE。 */
export function onPluginNotice(
  callback: (payload: { plugin: string; chatId?: string | null; effect: { type: string; text: string } }) => void,
) {
  if (isBrowserPreview()) return Promise.resolve(() => {});
  if (isWebBridge()) return subscribe('plugin-notice', (payload) => callback(payload as never));
  return listen<{ plugin: string; chatId?: string | null; effect: { type: string; text: string } }>(
    'plugin-notice',
    ({ payload }) => callback(payload),
  );
}
