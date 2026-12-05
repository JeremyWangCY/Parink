import type {
  AcuDiceState,
  BackupPreview,
  BeforeSendOutcome,
  CardSummary,
  CharacterCard,
  ChatMemory,
  ChatSummary,
  DiceCheck,
  DocumentSummary,
  ExportReport,
  FrameContext,
  GalleryGroup,
  Illustration,
  ImagePreset,
  Message,
  ModelProfile,
  PluginCommandResult,
  PluginCommandSpec,
  PluginConfigBundle,
  PluginContributionBundle,
  PresetListEntry,
  PromptPreview,
  RollbackSnapshotSummary,
  RuntimeLogConfig,
  RuntimeLogEntry,
  RuntimeLogPage,
  RuntimeLogSummary,
  Sheet,
  SheetListEntry,
  TableData,
  UsageSummary,
  WebSearchConfig,
  WorkbenchExternalDraft,
  WorkbenchTrialResult,
  WorldbookBinding,
  WorldbookDetail,
  WorldbookSummary,
  WorldbookUsage,
  WorldbookWorkbenchState,
  WritingSkill,
} from '../types';

const DEMO_CARDS: CardSummary[] = [
  {
    id: 'demo-card-1',
    name: '艾德里安 · 阿卡姆调查员',
    creator: 'Parink',
    tags: ['克苏鲁', '调查', '跑团'],
    hasCover: false,
    sourceSha256: 'demo1',
    cardSha256: 'demo1',
    importedAt: Date.now() - 86400_000 * 3,
    updatedAt: Date.now() - 3600_000,
  },
  {
    id: 'demo-card-2',
    name: '薇拉 · 雾港古董商',
    creator: 'Parink',
    tags: ['1920s', '古董', '线索'],
    hasCover: false,
    sourceSha256: 'demo2',
    cardSha256: 'demo2',
    importedAt: Date.now() - 86400_000 * 7,
    updatedAt: Date.now() - 7200_000,
  },
  {
    id: 'demo-card-3',
    name: '科尔 · 灯塔守夜人',
    creator: 'Parink',
    tags: ['航海', '怪谈', '生存'],
    hasCover: false,
    sourceSha256: 'demo3',
    cardSha256: 'demo3',
    importedAt: Date.now() - 86400_000 * 12,
    updatedAt: Date.now() - 14400_000,
  },
];

const DEMO_CARD_DETAIL: CharacterCard = {
  raw: {},
  spec: 'chara_card_v3',
  name: '艾德里安 · 阿卡姆调查员',
  description: '米斯卡托尼克大学档案室的调查员，靠旧报纸与船运清单拼凑阿卡姆地下的真相。',
  personality: '谨慎、爱记录、对超自然现象先怀疑后取证，说话简短克制。',
  scenario: '1925 年秋，雾港灯塔连续三夜熄灭，调查员带着委托书抵达码头。',
  firstMes: '灯塔的探照灯扫过海面，第三次停在了不该有的方位。',
  mesExample: '',
  systemPrompt: '',
  postHistoryInstructions: '',
  creatorNotes: '示例角色卡（浏览器设计预览模式）',
  creator: 'Parink',
  characterVersion: '3.0',
  tags: ['克苏鲁', '调查', '跑团'],
  alternateGreetings: ['他把航海日志推过桌面，指尖压住那页被撕掉的编号。'],
  extensions: {},
  book: {
    name: '阿卡姆 · 1925 设定集',
    scanDepth: 4,
    tokenBudget: 2048,
    recursive: true,
    entries: [
      {
        id: 1,
        comment: '调查员守则',
        keys: ['调查员', '理智'],
        secondaryKeys: [],
        content: '调查员须记录每次检定结果与理智损失；理智值低于 20 时进入不定时疯狂。',
        enabled: true,
        constant: true,
        selective: false,
        insertionOrder: 100,
        position: 'before_char',
        raw: { uid: 1, comment: '调查员守则', enabled: true, disable: false },
      },
      {
        id: 2,
        comment: '灯塔低语异象',
        keys: ['灯塔', '大雾'],
        secondaryKeys: [],
        content: '灯塔每逢大雾便停转，海面会映出一座不在海图上的礁岛。',
        enabled: true,
        constant: false,
        selective: false,
        insertionOrder: 90,
        position: 'before_char',
        raw: { uid: 2, comment: '灯塔低语异象', enabled: true, disable: false },
      },
      {
        id: 3,
        comment: '地窖暗道（未启用）',
        keys: ['地窖', '暗道'],
        secondaryKeys: [],
        content: '古董店地窖的石阶通向一段被砖封的码头旧道。',
        enabled: false,
        constant: false,
        selective: false,
        insertionOrder: 80,
        position: 'after_char',
        raw: { uid: 3, comment: '地窖暗道（未启用）', enabled: false, disable: true },
      },
    ],
  },
};

const DEMO_CHATS: ChatSummary[] = [
  {
    id: 'demo-chat-1',
    cardId: 'demo-card-1',
    title: '雾港灯塔的第一夜',
    openingId: 'primary',
    preview: '守夜人失踪三天，灯却还在转……',
    createdAt: Date.now() - 7200_000,
    updatedAt: Date.now() - 120_000,
    floors: 4,
  },
  {
    id: 'demo-chat-2',
    cardId: 'demo-card-1',
    title: '分支：地窖里的航海日志',
    openingId: 'primary',
    preview: '灯塔的探照灯停在一段不该有的方位。',
    createdAt: Date.now() - 86400_000,
    updatedAt: Date.now() - 3600_000 * 5,
    floors: 12,
  },
];

const demoWorldbookBindings = new Map<string, WorldbookBinding>();
const demoWorldbookBinding = (cardId: string): WorldbookBinding =>
  demoWorldbookBindings.get(cardId) ?? {
    primary: cardId === DEMO_CARDS[0].id ? DEMO_CARD_DETAIL.book?.name ?? null : null,
    additional: [],
  };

const DEMO_MESSAGES: Message[] = [
  {
    id: 101,
    chatId: 'demo-chat-1',
    seq: 0,
    role: 'opening',
    content:
      '雾从海面漫上码头，把灯塔的光拉成一条浑浊的带子。\n\n艾德里安合上档案夹，把那张写着委托的纸条压回口袋。*他抬头望向第三次熄灭的灯室，指尖在栏杆上敲了两下。*\n\n「守夜人失踪三天，灯却还在转。你打算先查灯室，还是先去问码头的人？」',
    createdAt: Date.now() - 3600_000,
    variables: JSON.stringify({ stat_data: { 理智: 62, 体力: 55, 地点: '雾港码头', 时间: '1925-10-03 21:40' } }, null, 2),
    swipes: null,
    swipeId: 0,
  },
  {
    id: 102,
    chatId: 'demo-chat-1',
    seq: 1,
    role: 'user',
    content: '我把航海日志摊在桌上，翻到被撕掉编号的那一页。「这艘船三天前就该进港，但码头记录里没有它。灯塔的转数，也正好在那天变了。」',
    createdAt: Date.now() - 2400_000,
    variables: null,
    swipes: null,
    swipeId: 0,
  },
  {
    id: 103,
    chatId: 'demo-chat-1',
    seq: 2,
    role: 'assistant',
    content:
      '艾德里安把那页日志对着灯举起来，纸背透出一行被反复描过的铅笔字。\n\n> 「撕口是新的，编号是旧的……」他压低声音，像是怕被码头上的人听见。\n\n「这艘船不在海图上，但灯塔的转数记录里，三天前有人手动改过方位。*他把日志合上，顺手在边缘记下一行字。*」\n\n「我们有两个选择：现在上灯室看齿轮箱，或者先去查是谁改了记录。你要先动哪个？」',
    createdAt: Date.now() - 1200_000,
    variables: JSON.stringify({ stat_data: { 理智: 58, 体力: 51, 持有物品: ['航海日志'], 地点: '灯塔灯室', 时间: '1925-10-03 22:15' } }, null, 2),
    swipes: JSON.stringify(['版本一', '版本二']),
    swipeId: 1,
  },
];

const DEMO_PROFILES: ModelProfile[] = [
  {
    id: 'prof-ds',
    name: 'DeepSeek V3 · 正文',
    kind: 'openai',
    endpoint: 'https://api.deepseek.com',
    model: 'deepseek-chat',
    temperature: 0.8,
    maxTokens: 4096,
    updatedAt: Date.now(),
    serviceId: 'svc-ds',
    serviceName: 'DeepSeek',
    reasoning: 'medium',
    contextSize: 65536,
  },
  {
    id: 'prof-claude',
    name: 'Claude Sonnet · 审校',
    kind: 'claude',
    endpoint: 'https://api.anthropic.com',
    model: 'claude-sonnet-4-5',
    temperature: 0.6,
    maxTokens: 4096,
    updatedAt: Date.now(),
    serviceId: 'svc-claude',
    serviceName: 'Anthropic',
    reasoning: 'high',
    contextSize: 128000,
  },
];

const DEMO_USAGE: UsageSummary = {
  totals: {
    inputTokens: 18420,
    cachedTokens: 12300,
    outputTokens: 2150,
    calls: 4,
    millis: 9420,
    toolCalls: 2,
    firstTokenMillis: 410,
    cacheHitPct: 67,
    estimatedCostUsd: 0.0148,
  },
  byStage: [
    { stage: 'plan', calls: 1, inputTokens: 4200, cachedTokens: 2800, outputTokens: 320, millis: 1850, firstTokenMillis: 310, toolCalls: 2, costUsd: 0.0021 },
    { stage: 'write', calls: 1, inputTokens: 9600, cachedTokens: 6900, outputTokens: 1280, millis: 5230, firstTokenMillis: 490, toolCalls: 0, costUsd: 0.0089 },
    { stage: 'tables', calls: 1, inputTokens: 2800, cachedTokens: 1700, outputTokens: 310, millis: 1410, firstTokenMillis: 390, toolCalls: 0, costUsd: 0.0023 },
    { stage: 'review', calls: 1, inputTokens: 1820, cachedTokens: 900, outputTokens: 240, millis: 930, firstTokenMillis: 450, toolCalls: 0, costUsd: 0.0015 },
  ],
  rounds: [
    { at: Date.now() - 60_000, chatId: 'demo-chat-1', stage: 'plan', model: 'deepseek-chat', inputTokens: 4200, cachedTokens: 2800, outputTokens: 320, millis: 1850, firstTokenMillis: 310, toolCalls: 2, costUsd: 0.0021 },
    { at: Date.now() - 45_000, chatId: 'demo-chat-1', stage: 'write', model: 'claude-sonnet-4-5', inputTokens: 9600, cachedTokens: 6900, outputTokens: 1280, millis: 5230, firstTokenMillis: 490, toolCalls: 0, costUsd: 0.0089 },
    { at: Date.now() - 25_000, chatId: 'demo-chat-1', stage: 'tables', model: 'deepseek-chat', inputTokens: 2800, cachedTokens: 1700, outputTokens: 310, millis: 1410, firstTokenMillis: 390, toolCalls: 0, costUsd: 0.0023 },
    { at: Date.now() - 10_000, chatId: 'demo-chat-1', stage: 'review', model: 'gpt-4o-mini', inputTokens: 1820, cachedTokens: 900, outputTokens: 240, millis: 930, firstTokenMillis: 450, toolCalls: 0, costUsd: 0.0015 },
  ],
};

const DEMO_PREVIEW: PromptPreview = {
  tokens: 1842,
  activatedWorldBook: ['调查员守则', '灯塔低语异象'],
  userChars: 86,
  assistantChars: 342,
  worldBookEntries: [
    { index: 0, uid: 1, comment: '调查员守则', keys: ['调查员', '理智'], enabled: true, constant: true, activated: true },
    { index: 1, uid: 2, comment: '灯塔低语异象', keys: ['灯塔', '大雾'], enabled: true, constant: false, activated: true },
    { index: 2, uid: 3, comment: '地窖暗道（未启用）', keys: ['地窖', '暗道'], enabled: false, constant: false, activated: false },
  ],
  messages: [
    { role: 'system', content: '你正在扮演艾德里安。保持克制的调查叙事，先取证再下结论，不替玩家做决定。\n【调查员守则】调查员须记录每次检定结果与理智损失；理智值低于 20 时进入不定时疯狂。' },
    { role: 'assistant', content: DEMO_MESSAGES[0].content },
    { role: 'user', content: DEMO_MESSAGES[1].content },
  ],
};

const DEMO_MEMORY: ChatMemory = {
  summaries: [
    { from: 1, to: 3, text: '雾港灯塔连续三夜熄灭，玩家带着缺页的航海日志找到艾德里安；日志上的编号与灯塔转数记录改动吻合，二人决定今夜上灯室。' },
  ],
  tables: [],
  options: { at: 103, items: ['说明日志来历', '追问灯塔转数记录', '直接上灯室看齿轮箱'] },
  script: [],
};

const DEMO_SETTINGS: Record<string, string> = {
  theme: 'light',
  default_profile_id: 'prof-ds',
  reading_font_size: '16',
  reading_line_height: '1.7',
  reading_serif: 'true',
  streaming: 'true',
  auto_scroll: 'true',
  mvu_enabled: 'true',
  memory_enabled: 'true',
  table_enabled: 'true',
  plugin_dice: 'true',
  plugin_sheets: 'true',
};

const DEMO_PLUGINS: DocumentSummary[] = [
  { kind: 'plugin', id: 'web-search', name: '联网搜索', updatedAt: Date.now() },
  { kind: 'plugin', id: 'z-illustration', name: '插图生成', updatedAt: Date.now() },
];

const DEMO_SHEETS: Sheet[] = [
  {
    name: '主角信息',
    ddl: '',
    note: '',
    examples: '',
    periodic: false,
    keyed: false,
    index: ['姓名'],
    export: null,
    schema: {
      table: 'actors',
      label: '主角信息',
      maxRows: 1,
      columns: [
        { name: 'row_id', label: '行号', notNull: true, unique: true, integer: true },
        { name: '姓名', label: '姓名', notNull: true, unique: false, integer: false },
        { name: '身份', label: '身份', notNull: false, unique: false, integer: false },
        { name: 'base_attributes', label: '基础属性', notNull: false, unique: false, integer: false },
        { name: 'special_attributes', label: '特有属性', notNull: false, unique: false, integer: false },
        { name: '随身物品', label: '随身物品', notNull: false, unique: false, integer: false },
      ],
    },
  },
  {
    name: '重要角色',
    ddl: '',
    note: '',
    examples: '',
    periodic: false,
    keyed: true,
    index: ['姓名'],
    export: null,
    schema: {
      table: 'important_npc',
      label: '重要角色',
      maxRows: null,
      columns: [
        { name: 'row_id', label: '行号', notNull: true, unique: true, integer: true },
        { name: '姓名', label: '姓名', notNull: true, unique: false, integer: false },
        { name: '性别', label: '性别', notNull: false, unique: false, integer: false },
        { name: '所在地点', label: '所在地点', notNull: false, unique: false, integer: false },
        { name: '在场状态', label: '在场状态', notNull: false, unique: false, integer: false },
        { name: 'base_attributes', label: '基础属性', notNull: false, unique: false, integer: false },
        { name: 'special_attributes', label: '特有属性', notNull: false, unique: false, integer: false },
        { name: '人际关系', label: '人际关系', notNull: false, unique: false, integer: false },
      ],
    },
  },
  {
    name: '纪要表',
    ddl: '',
    note: '',
    examples: '',
    periodic: true,
    frequency: 5,
    keyed: true,
    index: ['编码索引'],
    export: null,
    schema: {
      table: 'chronicle',
      label: '纪要表',
      maxRows: null,
      columns: [
        { name: 'row_id', label: '行号', notNull: true, unique: true, integer: true },
        { name: '编码索引', label: '编码索引', notNull: true, unique: true, integer: false },
        { name: '时间跨度', label: '时间跨度', notNull: false, unique: false, integer: false },
        { name: '概览', label: '概览', notNull: false, unique: false, integer: false },
        { name: '纪要', label: '纪要', notNull: false, unique: false, integer: false },
      ],
    },
  },
];

const DEMO_TABLE_DATA: TableData = {
  actors: [{
    row_id: '1',
    姓名: '艾德里安·卡特',
    身份: '调查员 · 档案室',
    base_attributes: '力量:42; 敏捷:58; 体质:47; 智力:71; 感知:66; 魅力:38',
    special_attributes: '图书馆使用:78; 侦查:61; 说服:23',
    随身物品: '放大镜、缺页航海日志、左轮手枪',
  }],
  important_npc: [
    {
      row_id: '1', 姓名: '薇拉·霍恩', 性别: '女', 所在地点: '雾港古董店', 在场状态: '在场',
      base_attributes: '力量:31; 敏捷:44; 体质:39; 智力:76; 感知:72; 魅力:55',
      special_attributes: '估价:81; 历史:47',
      人际关系: '艾德里安:委托关系',
    },
    {
      row_id: '2', 姓名: '科尔·布莱克', 性别: '男', 所在地点: '灯塔灯室', 在场状态: '离场',
      base_attributes: '力量:22; 敏捷:69; 体质:35; 智力:53; 感知:80; 魅力:64',
      special_attributes: '导航:74; 攀爬:58',
      人际关系: '艾德里安:共同委托人',
    },
  ],
  chronicle: [
    { row_id: '1', 编码索引: 'AM0001', 时间跨度: '2024-10-02 16:30 ~ 16:42', 概览: '码头接到委托', 纪要: '艾德里安在码头见到委托人，对方交出一本缺页的航海日志。' },
    { row_id: '2', 编码索引: 'AM0002', 时间跨度: '2024-10-02 16:42 ~ 17:05', 概览: '核对灯塔记录', 纪要: '转数记录显示三天前有人手动改过方位，笔迹与日志一致。' },
    { row_id: '3', 编码索引: 'AM0003', 时间跨度: '2024-10-02 17:05 ~ 17:20', 概览: '决定上灯室', 纪要: '二人约定今夜上灯室检查齿轮箱，顺带找守夜人下落。' },
  ],
};

export function isBrowserPreview(): boolean {
  if (typeof window === 'undefined') return false;
  // 本机 web 桥（真实后端）优先：它同样没有 Tauri 内核，但不能走假数据。
  if ((window as unknown as { __PARINK_WEB__?: boolean }).__PARINK_WEB__) return false;
  const hasTauri = Boolean(window.__TAURI_INTERNALS__);
  if (hasTauri) return false;
  return Boolean(import.meta.env?.DEV) || new URLSearchParams(window.location.search).get('preview') === '1';
}

type RecentChatPreview = ChatSummary & { cardName: string };

interface PreviewCommandMap {
  list_cards: CardSummary[];
  card_cover: string | null;
  read_card: CharacterCard;
  list_chats: ChatSummary[];
  create_chat: ChatSummary;
  rename_chat: void;
  delete_chat: void;
  delete_card: void;
  fork_chat: ChatSummary;
  recent_chats: RecentChatPreview[];
  list_recent_chats: RecentChatPreview[];
  list_messages: Message[];
  search_messages: Message[];
  save_user_message: Message;
  generate: Message;
  list_profiles: ModelProfile[];
  profile_key_present: boolean;
  media_key_present: boolean;
  settings_bundle: Record<string, string>;
  setting_set: void;
  usage_stats: UsageSummary;
  preview_prompt: PromptPreview;
  get_memory: ChatMemory;
  list_illustrations: Illustration[];
  list_all_illustrations: GalleryGroup[];
  list_gallery: DocumentSummary[];
  list_sheets: SheetListEntry[];
  sheet_detail: Sheet[];
  get_table_data: TableData;
  dice_check: DiceCheck;
  list_presets: PresetListEntry[];
  list_plugins: DocumentSummary[];
  list_ui_plugins: DocumentSummary[];
  list_plugin_contributions: PluginContributionBundle[];
  read_plugin_config: PluginConfigBundle;
  save_plugin_config: PluginConfigBundle;
  set_plugin_slot_enabled: string[];
  list_plugin_commands: PluginCommandSpec[];
  run_plugin_command: PluginCommandResult;
  plugin_before_send: BeforeSendOutcome;
  plugin_notify_chat_open: void;
  list_styles: DocumentSummary[];
  list_image_styles: ImagePreset[];
  list_writing_skills: { catalog: WritingSkill[]; enabled: string[] };
  list_worldbooks: WorldbookSummary[];
  read_worldbook: WorldbookDetail;
  write_worldbook: WorldbookDetail;
  get_worldbook_binding: WorldbookBinding;
  set_worldbook_binding: WorldbookBinding;
  worldbook_usage: WorldbookUsage;
  workbench_book_profile: WorldbookWorkbenchState;
  workbench_create_from_source: WorkbenchExternalDraft;
  import_card: CardSummary;
  workbench_trial_run: WorkbenchTrialResult;
  web_search_config: WebSearchConfig;
  render_floors: Record<string, string>;
  frame_context: FrameContext;
  acu_dice_state: AcuDiceState;
  acu_dice_call: string;
  get_log_config: RuntimeLogConfig;
  save_log_config: RuntimeLogConfig;
  query_runtime_logs: RuntimeLogPage;
  get_runtime_log_detail: RuntimeLogEntry;
  get_trace_logs: RuntimeLogSummary[];
  clear_runtime_logs: number;
  export_runtime_logs: number;
  list_rollback_snapshots: RollbackSnapshotSummary[];
  inspect_backup: BackupPreview;
  export_backup: number;
  export_selected_bundle: ExportReport;
  export_novel: number;
  export_chat: void;
  data_directory: string;
  plugin_result: void;
}

type PreviewHandlerMap = {
  [K in keyof PreviewCommandMap]: (args?: Record<string, unknown>) => PreviewCommandMap[K];
};

/** 只告警一次，避免走查时控制台被同一条刷屏。 */
const warnedCommands = new Set<string>();

function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value) && typeof value === 'object' && !Array.isArray(value);
}

const recentChatsHandler = (): RecentChatPreview[] =>
  DEMO_CHATS.map((c) => ({
    ...c,
    cardName: DEMO_CARDS.find((card) => card.id === c.cardId)?.name ?? DEMO_CARDS[0].name,
    preview: DEMO_MESSAGES.filter((m) => m.chatId === c.id).at(-1)?.content.slice(0, 60) ?? '',
  }));

/**
 * 与 Rust 端 `Store::create_chat` 对齐：取卡片开场白建对话，并把开场白写成 seq 0 的 opening 楼层。
 * 浏览器预览下没有真 store，这里用内存数组模拟，这样「新建对话」不会返回 null 把调用方打崩。
 */
const demoCardOpenings = (): { id: string; text: string }[] => {
  // read_card 在预览下统一返回 DEMO_CARD_DETAIL，这里必须用同一份数据，
  // 否则「开场白选择器」显示的选项和 create_chat 认得的 id 会对不上。
  const primary = DEMO_CARD_DETAIL.firstMes?.trim() ?? '';
  const alternates = DEMO_CARD_DETAIL.alternateGreetings ?? [];
  return [
    { id: 'primary', text: primary },
    ...alternates.map((text, index) => ({ id: `alternate:${index}`, text })),
  ].filter((item) => item.text.length > 0);
};

const createChatHandler = (args?: Record<string, unknown>): ChatSummary => {
  const cardId = String(args?.cardId ?? '');
  const card = DEMO_CARDS.find((item) => item.id === cardId);
  if (!card) throw new Error(`预览模式找不到角色卡：${cardId}`);
  const openings = demoCardOpenings();
  const requested = typeof args?.openingId === 'string' ? args.openingId : null;
  const opening = openings.find((item) => item.id === requested) ?? openings[0] ?? null;
  const now = Date.now();
  const id = `demo-chat-${now.toString(36)}`;
  const openingId = opening?.id ?? '';
  const chat: ChatSummary = {
    id,
    cardId,
    title: openingId.startsWith('alternate:') ? `${card.name} · 另一开场` : card.name,
    openingId,
    createdAt: now,
    updatedAt: now,
    preview: opening ? opening.text.slice(0, 60) : null,
    floors: opening ? 1 : 0,
  };
  DEMO_CHATS.unshift(chat);
  if (opening) {
    DEMO_MESSAGES.push({
      id: now, chatId: id, seq: 0, role: 'opening', content: opening.text,
      createdAt: now, variables: null, swipes: null, swipeId: 0,
    });
  }
  return chat;
};

const previewHandlers: PreviewHandlerMap = {
  list_cards: () => DEMO_CARDS,
  card_cover: () => null,
  read_card: () => DEMO_CARD_DETAIL,
  list_chats: (args) => {
    // 与 Rust 端一致：只返回这张卡的对话；预览里换卡后不会看到别的卡的楼层。
    const cardId = typeof args?.cardId === 'string' ? args.cardId : null;
    return cardId ? DEMO_CHATS.filter((chat) => chat.cardId === cardId) : DEMO_CHATS;
  },
  create_chat: createChatHandler,
  rename_chat: (args) => {
    const chat = DEMO_CHATS.find((item) => item.id === args?.id);
    if (chat) {
      chat.title = String(args?.title ?? chat.title);
      chat.updatedAt = Date.now();
    }
  },
  delete_chat: (args) => {
    const index = DEMO_CHATS.findIndex((item) => item.id === args?.id);
    if (index >= 0) {
      const [removed] = DEMO_CHATS.splice(index, 1);
      for (let i = DEMO_MESSAGES.length - 1; i >= 0; i -= 1) {
        if (DEMO_MESSAGES[i].chatId === removed.id) DEMO_MESSAGES.splice(i, 1);
      }
    }
  },
  delete_card: (args) => {
    const cardId = String(args?.id ?? '');
    const index = DEMO_CARDS.findIndex((item) => item.id === cardId);
    if (index >= 0) DEMO_CARDS.splice(index, 1);
    for (let i = DEMO_CHATS.length - 1; i >= 0; i -= 1) {
      if (DEMO_CHATS[i].cardId === cardId) DEMO_CHATS.splice(i, 1);
    }
  },
  fork_chat: (args) => {
    const source = DEMO_CHATS.find((item) => item.id === args?.chatId);
    if (!source) throw new Error('预览模式找不到要分支的对话');
    const throughSeq = typeof args?.throughSeq === 'number' ? args.throughSeq : null;
    const now = Date.now();
    const chat: ChatSummary = {
      ...source,
      id: `demo-chat-${now.toString(36)}`,
      title: `${source.title} · 分支`,
      createdAt: now,
      updatedAt: now,
    };
    DEMO_CHATS.unshift(chat);
    const copied = DEMO_MESSAGES.filter(
      (m) => m.chatId === source.id && (throughSeq === null || m.seq <= throughSeq),
    );
    for (const message of copied) {
      DEMO_MESSAGES.push({ ...message, id: message.id + now % 100000, chatId: chat.id });
    }
    chat.floors = copied.length;
    return chat;
  },
  recent_chats: recentChatsHandler,
  list_recent_chats: recentChatsHandler,
  list_messages: (args) => {
    const from = args?.from;
    if (typeof from === 'number') {
      if (typeof args?.before === 'number') throw new Error('不能同时指定前向和后向分页');
      return DEMO_MESSAGES.filter((m) => m.chatId === args?.chatId && m.seq >= from).slice(0, Number(args?.limit ?? 80));
    }
    const messages = DEMO_MESSAGES.filter((m) => m.chatId === args?.chatId && (typeof args?.before !== 'number' || m.seq < args.before));
    return messages.slice(-Number(args?.limit ?? 80));
  },
  search_messages: (args) => {
    const query = String(args?.query ?? '').trim().toLowerCase();
    return query ? DEMO_MESSAGES.filter((m) => m.chatId === args?.chatId && m.content.toLowerCase().includes(query)).slice(0, 100) : [];
  },
  save_user_message: (args) => {
    const chatId = String(args?.chatId ?? '');
    const last = DEMO_MESSAGES.filter((m) => m.chatId === chatId).at(-1);
    const message: Message = { id: Date.now(), chatId, seq: (last?.seq ?? -1) + 1, role: 'user', content: String(args?.text ?? ''), createdAt: Date.now(), variables: null, swipes: null, swipeId: 0 };
    DEMO_MESSAGES.push(message);
    return message;
  },
  generate: () => { throw new Error('浏览器预览不连接模型'); },
  list_profiles: () => DEMO_PROFILES,
  profile_key_present: () => true,
  media_key_present: () => false,
  settings_bundle: () => ({ ...DEMO_SETTINGS }),
  setting_set: (args) => {
    const k = String(args?.key ?? '');
    const v = args?.value;
    if (v == null) delete DEMO_SETTINGS[k];
    else DEMO_SETTINGS[k] = String(v);
  },
  usage_stats: () => DEMO_USAGE,
  preview_prompt: () => DEMO_PREVIEW,
  get_memory: () => DEMO_MEMORY,
  list_illustrations: () => [],
  list_all_illustrations: () => [],
  list_gallery: () => [],
  list_sheets: () => [{ name: '默认表格', active: true, sheets: DEMO_SHEETS.length, labels: DEMO_SHEETS.map((s) => s.name), updatedAt: Date.now() }],
  sheet_detail: () => DEMO_SHEETS,
  get_table_data: () => DEMO_TABLE_DATA,
  dice_check: (args) => {
    const target = Number(args?.dc ?? 50);
    const roll = 1 + Math.floor(Math.random() * 100);
    const success = roll <= target;
    const tier = roll <= 5 ? '大成功' : roll >= 96 ? '大失败' : success ? '成功' : '失败';
    return {
      expression: '1d100', total: roll, rolls: [roll], kept: [roll], modifier: 0,
      dc: target, success, margin: target - roll, mode: String(args?.mode ?? '普通'), candidates: [],
      target, threshold: target, difficulty: String(args?.mode ?? '普通'), tier, grade: null, attribute: '', text: '',
    };
  },
  list_presets: () => [],
  list_plugins: () => DEMO_PLUGINS,
  list_ui_plugins: () => [],
  list_plugin_contributions: () => [],
  read_plugin_config: (args) => ({ id: String(args?.id ?? ''), schema: [], values: {} }),
  save_plugin_config: (args) => ({
    id: String(args?.id ?? ''),
    schema: [],
    values: isRecord(args?.values) ? args.values : {},
  }),
  set_plugin_slot_enabled: () => [],
  list_plugin_commands: () => [],
  run_plugin_command: () => ({ handled: false, pluginName: '', output: null }),
  plugin_before_send: (args) => ({ text: String(args?.text ?? ''), cancelled: false, reply: null }),
  plugin_notify_chat_open: () => undefined,
  list_styles: () => [],
  list_image_styles: () => [],
  list_writing_skills: () => ({ catalog: [], enabled: [] }),
  list_worldbooks: () => [{ name: '阿卡姆 · 1925 设定集', entries: 3 }],
  read_worldbook: () => ({ name: '阿卡姆 · 1925 设定集', entries: DEMO_CARD_DETAIL.book?.entries ?? [] }),
  write_worldbook: (args) => ({
    name: String(args?.name ?? '新世界书'),
    entries: Array.isArray(args?.entries) ? args.entries : [],
  }),
  get_worldbook_binding: (args) => demoWorldbookBinding(String(args?.cardId ?? '')),
  set_worldbook_binding: (args) => {
    const rawBinding = isRecord(args?.binding) ? args.binding : {};
    const binding: WorldbookBinding = {
      primary: typeof rawBinding.primary === 'string' ? rawBinding.primary : null,
      additional: Array.isArray(rawBinding.additional) ? rawBinding.additional.filter((v): v is string => typeof v === 'string') : [],
    };
    demoWorldbookBindings.set(String(args?.cardId ?? ''), binding);
    return binding;
  },
  worldbook_usage: (args) => {
    const name = String(args?.name ?? '');
    return {
      name,
      cards: DEMO_CARDS.map((card) => {
        const binding = demoWorldbookBinding(card.id);
        return {
          cardId: card.id, cardName: card.name, primaryName: binding.primary ?? '',
          primary: binding.primary === name, additional: binding.additional.includes(name),
          chats: DEMO_CHATS.filter((chat) => chat.cardId === card.id),
        };
      }),
    };
  },
  workbench_book_profile: (args) => ({
    profile: { name: String(args?.name ?? '阿卡姆 · 1925 设定集'), enabled: true, model: 'DeepSeek', updatedAt: Date.now(), analysis: '', bookEdits: [], review: [] },
    entriesCount: 3,
    constantCount: 1,
    oldTags: [],
  }),
  workbench_create_from_source: (args) => {
    const kind = args?.kind === 'card' ? 'card' : 'worldbook';
    const name = String(args?.name ?? '新设定集');
    const webUsed = Boolean(args?.webSearch);
    const entries = [
      { id: 1, comment: `${name} · 总览`, constant: true, selective: false, enabled: true, keys: [], secondaryKeys: [], position: 'before_char', insertionOrder: 100, content: `基于「${name}」整理的核心舞台背景、阵营格局与叙事基调。`, raw: {} },
      { id: 2, comment: '核心人物与关系', constant: false, selective: true, enabled: true, keys: [name, '主角'], secondaryKeys: ['立场', '冲突'], position: 'before_char', insertionOrder: 110, content: '关键人物立场、目标与隐藏矛盾，仅在同时提及相关语境时精准注入。', raw: {} },
      { id: 3, comment: '地理与风物规则', constant: false, selective: false, enabled: true, keys: ['城池', '地理', '规则'], secondaryKeys: [], position: 'after_char', insertionOrder: 120, content: '主要舞台、交通要道与世界运转法则。', raw: {} },
    ];
    return {
      kind,
      name,
      analysis: '目标：将输入素材拆分为分层世界书（1 条常驻总览 + 2 条按需触发）。\n红线：不篡改原素材事实，不跨条重复堆砌，不使用单字泛化关键词。\n验收：常驻预算受控、次关键词防误触生效、全部条目可逐条勾选采纳。',
      webUsed,
      usedSkills: kind === 'card' ? ['card-design', 'opening-craft'] : ['worldbook-design'],
      entries,
      cardRaw: kind === 'card' ? { spec: 'chara_card_v2', spec_version: '2.0', data: { name, description: `${name} 角色设定`, personality: '冷静克制', scenario: '雾港码头 · 委托交接', first_mes: '雾从海面漫上码头，灯塔的探照灯第三次停在错误的方位。他把委托书推到桌沿，等你先开口。', tags: ['工作台新建'] } } : null,
    };
  },
  import_card: (args) => {
    const rawObj = isRecord(args?.raw) ? args.raw : {};
    const dataObj = isRecord(rawObj.data) ? rawObj.data : {};
    const now = Date.now();
    return {
      id: `demo-${now}`,
      name: String(dataObj.name ?? '新角色卡'),
      creator: 'Parink 工作台',
      tags: ['工作台新建'],
      hasCover: false,
      sourceSha256: `demo-${now}`,
      cardSha256: `demo-${now}`,
      importedAt: now,
      updatedAt: now,
    };
  },
  workbench_trial_run: () => ({
    reply: '煤油灯在灯室里晃了两下，他把航海日志推到铁桌上，指尖压住那页被撕掉的编号：“先别碰齿轮箱。你告诉我，这本日志是谁交给你的，我们再决定要不要动它。”',
    checks: [
      { id: 'reply_length', label: '正文有效（76 字）', pass: true },
      { id: 'no_hijack', label: '未替玩家抢话', pass: true },
      { id: 'tags_balanced', label: '标签闭合且无旧标签残留', pass: true },
    ],
    elapsedMs: 1420,
  }),
  web_search_config: () => ({ enabled: true, endpoint: '', maxResults: 8, region: 'zh-CN', timeoutSecs: 20, keyPresent: false }),
  render_floors: () => ({}),
  frame_context: () => ({ data: {}, scripts: [] }),
  acu_dice_state: () => ({
    roster: ['主角'],
    attributesByCharacter: { 主角: { 力量: 52, 敏捷: 68, 体质: 49, 智力: 74, 感知: 82, 魅力: 91 } },
    sourcesByCharacter: { 主角: { 力量: '记录表', 敏捷: '记录表', 体质: '记录表', 智力: '记录表', 感知: '记录表', 魅力: '记录表' } },
    tableNames: ['actors'],
    describe: '主角信息',
    hasTables: true,
    hasMvu: false,
    suggestions: [
      { label: '沿外壁铁梯攀上灯室，避开码头巡夜人', command: '检定 敏捷 难度=困难', caption: '敏捷 · 困难', fixed: null, unknownDifficulty: null, error: null },
      { label: '细察齿轮箱的改装痕迹与油污走向', command: '检定 感知 难度=极难', caption: '感知 · 极难', fixed: null, unknownDifficulty: null, error: null },
      { label: '直接出示委托书，要求调阅灯塔值班记录', command: '无', caption: '无', fixed: '无', unknownDifficulty: null, error: null },
    ],
    options: ['沿外壁铁梯攀上灯室，避开码头巡夜人', '细察齿轮箱的改装痕迹与油污走向'],
    tableChips: ['沿外壁铁梯攀上灯室，避开码头巡夜人', '细察齿轮箱的改装痕迹与油污走向'],
    history: [],
    pendingCount: 0,
  }),
  acu_dice_call: (args) => {
    const callArgs = isRecord(args?.args) ? args.args : {};
    const cmd = String(callArgs.command ?? '检定 敏捷 难度=困难');
    const isExtreme = cmd.includes('极难');
    const isHard = cmd.includes('困难');
    const base = cmd.includes('感知') ? 82 : 68;
    const target = isExtreme ? Math.floor(base / 5) : isHard ? Math.floor(base / 2) : base;
    const roll = Math.floor(Math.random() * 100) + 1;
    const tier = roll <= 5 ? '大成功' : roll >= 96 ? '大失败' : roll <= Math.floor(base / 5) ? '极难成功' : roll <= Math.floor(base / 2) ? '困难成功' : roll <= base ? '普通成功' : '失败';
    const pass = roll <= target;
    const label = cmd.includes('感知') ? '感知' : '敏捷';
    const diff = isExtreme ? '极难' : isHard ? '困难' : '常规';
    return `【检定】${label}（${diff}，目标≤${target}）：1d100=${roll} → ${pass ? tier : (roll >= 96 ? '大失败' : '失败')}`;
  },
  get_log_config: () => ({
    enabled: true,
    categories: { llm: true, stage: true, tool: true, table: true, media: true, script: true, dice: true, ipc: false },
    maxEntries: 2000,
    maxBodyBytes: 65536,
    capturePayloads: true,
  }),
  save_log_config: (args) => {
    const cfg = isRecord(args?.config) ? args.config : {};
    return {
      enabled: Boolean(cfg.enabled ?? true),
      categories: isRecord(cfg.categories) ? (cfg.categories as Record<string, boolean>) : {},
      maxEntries: Number(cfg.maxEntries ?? 2000),
      maxBodyBytes: Number(cfg.maxBodyBytes ?? 65536),
      capturePayloads: Boolean(cfg.capturePayloads ?? true),
    };
  },
  query_runtime_logs: () => {
    const now = Date.now();
    const all: RuntimeLogSummary[] = [
      {
        id: 105, traceId: 'gen-a1b2c3d4e5f6', category: 'stage', level: 'info', action: 'generate.turn', status: 'ok',
        summary: '本轮生成完成（楼层 #12）', chatId: 'chat-1', model: 'deepseek-chat', durationMs: 6420, ttftMs: null,
        tokensIn: 4820, tokensOut: 1120, httpStatus: 200, errorCode: null, errorMessage: null, hasInput: true, hasOutput: true, createdAt: now - 4000,
      },
      {
        id: 104, traceId: 'gen-a1b2c3d4e5f6', category: 'table', level: 'error', action: 'table.sql', status: 'error',
        summary: 'SQL 执行部分失败（变更 1 行，失败 1 条）', chatId: 'chat-1', model: 'deepseek-chat', durationMs: 1480, ttftMs: null,
        tokensIn: 2150, tokensOut: 340, httpStatus: null, errorCode: 'SQL_ERROR', errorMessage: 'SQLite error: no such column: mood_state',
        hasInput: true, hasOutput: true, createdAt: now - 5200,
      },
      {
        id: 103, traceId: 'gen-a1b2c3d4e5f6', category: 'llm', level: 'info', action: 'generate.write', status: 'ok',
        summary: '正文生成完成（1284 字，工具 1 次）', chatId: 'chat-1', model: 'deepseek-chat', durationMs: 3910, ttftMs: 780,
        tokensIn: 4820, tokensOut: 1120, httpStatus: 200, errorCode: null, errorMessage: null, hasInput: true, hasOutput: true, createdAt: now - 6800,
      },
      {
        id: 102, traceId: 'gen-a1b2c3d4e5f6', category: 'tool', level: 'info', action: 'tool.search_book', status: 'ok',
        summary: '工具 search_book 返回 612 字', chatId: 'chat-1', model: null, durationMs: 42, ttftMs: null,
        tokensIn: null, tokensOut: null, httpStatus: null, errorCode: null, errorMessage: null, hasInput: true, hasOutput: true, createdAt: now - 9200,
      },
      {
        id: 101, traceId: 'gen-a1b2c3d4e5f6', category: 'stage', level: 'info', action: 'generate.plan', status: 'ok',
        summary: '构思完成（246 字）', chatId: 'chat-1', model: 'deepseek-chat', durationMs: 1030, ttftMs: 420,
        tokensIn: 1640, tokensOut: 246, httpStatus: 200, errorCode: null, errorMessage: null, hasInput: true, hasOutput: true, createdAt: now - 10400,
      },
      {
        id: 100, traceId: 'dice-998877665544', category: 'dice', level: 'info', action: 'dice.check', status: 'ok',
        summary: '【检定】感知（困难，目标≤41）：1d100=28 → 困难成功', chatId: 'chat-1', model: null, durationMs: 3, ttftMs: null,
        tokensIn: null, tokensOut: null, httpStatus: null, errorCode: null, errorMessage: null, hasInput: true, hasOutput: true, createdAt: now - 15000,
      },
    ];
    return {
      items: all,
      total: all.length,
      stats: {
        total: all.length, errorCount: 1, warnCount: 0, avgDurationMs: 2148, p95DurationMs: 6420, maxDurationMs: 6420,
        errorBuckets: [{ code: 'SQL_ERROR', title: 'SQL / 表格', count: 1 }],
      },
    };
  },
  get_runtime_log_detail: (args) => {
    const id = Number(args?.id ?? 104);
    const isErr = id === 104;
    return {
      id,
      traceId: id >= 101 ? 'gen-a1b2c3d4e5f6' : 'dice-998877665544',
      category: isErr ? 'table' : 'llm',
      level: isErr ? 'error' : 'info',
      action: isErr ? 'table.sql' : 'generate.write',
      status: isErr ? 'error' : 'ok',
      summary: isErr ? 'SQL 执行部分失败（变更 1 行，失败 1 条）' : '正文生成完成（1284 字，工具 1 次）',
      chatId: 'chat-1',
      model: 'deepseek-chat',
      durationMs: isErr ? 1480 : 3910,
      ttftMs: isErr ? null : 780,
      tokensIn: isErr ? 2150 : 4820,
      tokensOut: isErr ? 340 : 1120,
      httpStatus: isErr ? null : 200,
      inputText: isErr
        ? "UPDATE 主角 SET mood_state = '警惕' WHERE 姓名 = '艾德里安';"
        : '[#1 system | 2410 chars]\n你是互动叙事导演……\n\n[#2 user | 42 chars]\n登上灯塔外梯，借雾色细察齿轮箱的改装痕迹。',
      outputText: isErr
        ? 'SQLite error: no such column: mood_state'
        : '<contents>灯室的铁梯在雾里泛着凉，齿轮箱外壳那道新划痕顺着油污走向，一路指向锁死的检修口……</contents>',
      errorCode: isErr ? 'SQL_ERROR' : null,
      errorMessage: isErr ? 'SQLite error: no such column: mood_state' : null,
      errorAnalysis: isErr ? {
        code: 'SQL_ERROR',
        title: 'SQL / 记录表执行错误',
        rootCause: '记录表 SQL 语法错误、列名与当前表结构不一致，或违反主键/唯一约束。',
        locationHint: "UPDATE 主角 SET mood_state = '警惕' WHERE 姓名 = '艾德里安';",
        suggestion: '查看「输入」页中的 SQL 语句与实际表列名是否一致，或在工作台「表格」页核对 DDL 定义。',
        retryable: true,
      } : null,
      metaJson: JSON.stringify({ endpoint: 'https://api.deepseek.com/v1', tools: 4 }),
      createdAt: Date.now() - 5200,
    };
  },
  get_trace_logs: () => {
    const now = Date.now();
    return [
      { id: 101, traceId: 'gen-a1b2c3d4e5f6', category: 'stage', level: 'info', action: 'generate.plan', status: 'ok', summary: '构思完成（246 字）', model: 'deepseek-chat', durationMs: 1030, ttftMs: 420, hasInput: true, hasOutput: true, createdAt: now - 10400 },
      { id: 102, traceId: 'gen-a1b2c3d4e5f6', category: 'tool', level: 'info', action: 'tool.search_book', status: 'ok', summary: '工具 search_book 返回 612 字', durationMs: 42, hasInput: true, hasOutput: true, createdAt: now - 9200 },
      { id: 103, traceId: 'gen-a1b2c3d4e5f6', category: 'llm', level: 'info', action: 'generate.write', status: 'ok', summary: '正文生成完成（1284 字）', model: 'deepseek-chat', durationMs: 3910, ttftMs: 780, hasInput: true, hasOutput: true, createdAt: now - 6800 },
      { id: 104, traceId: 'gen-a1b2c3d4e5f6', category: 'table', level: 'error', action: 'table.sql', status: 'error', summary: 'SQL 执行部分失败', model: 'deepseek-chat', durationMs: 1480, errorCode: 'SQL_ERROR', errorMessage: 'no such column: mood_state', hasInput: true, hasOutput: true, createdAt: now - 5200 },
      { id: 105, traceId: 'gen-a1b2c3d4e5f6', category: 'stage', level: 'info', action: 'generate.turn', status: 'ok', summary: '本轮生成完成（楼层 #12）', model: 'deepseek-chat', durationMs: 6420, hasInput: true, hasOutput: true, createdAt: now - 4000 },
    ];
  },
  clear_runtime_logs: () => 0,
  export_runtime_logs: () => 2048,
  list_rollback_snapshots: () => [],
  inspect_backup: () => ({
    selection: null,
    cards: DEMO_CARDS.length,
    chats: DEMO_CHATS.length,
    messages: DEMO_MESSAGES.length,
    replacedChats: 0,
  }),
  export_backup: () => 65536,
  export_selected_bundle: (args) => {
    const sel = isRecord(args?.selection) ? args.selection : {};
    const section = (selected: boolean, entries: number, bytes: number) =>
      selected ? { selected: true, entries, bytes } : { selected: false, entries: 0, bytes: 0 };
    const settings = section(Boolean(sel.settings), 12, 4096);
    const texts = section(Boolean(sel.texts), DEMO_CHATS.length + DEMO_MESSAGES.length, 16384);
    const illustrations = section(Boolean(sel.illustrations), 2, 32768);
    const api = section(Boolean(sel.api), DEMO_PROFILES.length, 2048);
    const cards = section(Boolean(sel.cards), DEMO_CARDS.length, 8192);
    return {
      settings,
      texts,
      illustrations,
      api,
      cards,
      entries: settings.entries + texts.entries + illustrations.entries + api.entries + cards.entries,
      bytes: settings.bytes + texts.bytes + illustrations.bytes + api.bytes + cards.bytes,
    };
  },
  export_novel: () => Math.max(1, DEMO_MESSAGES.filter((m) => m.role === 'assistant').length),
  export_chat: () => undefined,
  data_directory: () => 'C:\\Users\\Demo\\AppData\\Roaming\\dev.parink.app',
  plugin_result: () => undefined,
};

export async function previewInvoke<T>(cmd: string, args?: Record<string, unknown>): Promise<T> {
  const handler = (previewHandlers as Record<string, ((args?: Record<string, unknown>) => unknown) | undefined>)[cmd];
  if (handler) {
    return handler(args) as T;
  }
  // 预览只实现走查用到的命令。缺 handler 时静默返回 null 会让调用方拿 null 当对象用
  // （2026-12-05 实测：create_chat 返回 null → openChat(null) 抛 reading 'id'），
  // 所以这里留下一个可追踪的告警。
  if (!warnedCommands.has(cmd)) {
    warnedCommands.add(cmd);
    console.warn(`[preview] 命令 ${cmd} 未在 previewMock 中实现，返回 null`);
  }
  return null as T;
}
