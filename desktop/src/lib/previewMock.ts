import type {
  CardSummary,
  CharacterCard,
  ChatMemory,
  ChatSummary,
  DocumentSummary,
  DiceCheck,
  Illustration,
  Message,
  ModelProfile,
  PromptPreview,
  Sheet,
  TableData,
  UsageSummary,
  WorldbookBinding,
  WorldbookUsage,
} from '../types';

const DEMO_CARDS: CardSummary[] = [
  {
    id: 'demo-card-1',
    name: '林雾 · 雨夜茶馆',
    creator: 'Parink',
    tags: ['奇幻', '悬疑', '慢热'],
    hasCover: false,
    sourceSha256: 'demo1',
    cardSha256: 'demo1',
    importedAt: Date.now() - 86400_000 * 3,
    updatedAt: Date.now() - 3600_000,
  },
  {
    id: 'demo-card-2',
    name: '苏砚 · 轨交零号线',
    creator: 'Parink',
    tags: ['都市', '怪谈'],
    hasCover: false,
    sourceSha256: 'demo2',
    cardSha256: 'demo2',
    importedAt: Date.now() - 86400_000 * 7,
    updatedAt: Date.now() - 7200_000,
  },
  {
    id: 'demo-card-3',
    name: '白鸦 · 钟楼档案馆',
    creator: 'Parink',
    tags: ['蒸汽朋克', '推理'],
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
  name: '林雾 · 雨夜茶馆',
  description: '在旧城石板巷尽头经营一间只在雨夜亮灯的茶馆，收集客人们遗落的时间与秘密。',
  personality: '冷静克制、观察敏锐、语气温润却保有分寸感。',
  scenario: '梅雨季的深夜，巷口铜铃轻响，炉上老陶壶正滚着水汽。',
  firstMes: '铜铃响过第三声，门帘掀起一阵潮湿的风。',
  mesExample: '',
  systemPrompt: '',
  postHistoryInstructions: '',
  creatorNotes: '示例角色卡（浏览器设计预览模式）',
  creator: 'Parink',
  characterVersion: '3.0',
  tags: ['奇幻', '悬疑', '慢热'],
  alternateGreetings: ['她把刚沏好的岩茶推到桌沿，指节轻轻叩了叩桌面。'],
  extensions: {},
  book: {
    name: '旧城雨夜设定集',
    scanDepth: 4,
    tokenBudget: 2048,
    recursive: true,
    entries: [
      {
        id: 1,
        comment: '雨夜茶馆规矩',
        keys: ['茶馆', '规矩'],
        secondaryKeys: [],
        content: '凡雨夜入馆者，须以一段未曾向人提起的往事换一壶热茶。',
        enabled: true,
        constant: true,
        selective: false,
        insertionOrder: 100,
        position: 'before_char',
        raw: { uid: 1, comment: '雨夜茶馆规矩', enabled: true, disable: false },
      },
      {
        id: 2,
        comment: '旧城钟声异象',
        keys: ['钟声', '三点十七分'],
        secondaryKeys: [],
        content: '钟楼每逢大雨便停在三点十七分，巷内水洼会倒映出十年前的街景。',
        enabled: true,
        constant: false,
        selective: false,
        insertionOrder: 90,
        position: 'before_char',
        raw: { uid: 2, comment: '旧城钟声异象', enabled: true, disable: false },
      },
      {
        id: 3,
        comment: '地下书库密道（未启用）',
        keys: ['书库', '密道'],
        secondaryKeys: [],
        content: '茶馆后院井台下藏着通往旧城档案馆的石阶。',
        enabled: false,
        constant: false,
        selective: false,
        insertionOrder: 80,
        position: 'after_char',
        raw: { uid: 3, comment: '地下书库密道（未启用）', enabled: false, disable: true },
      },
    ],
  },
};

const DEMO_CHATS: ChatSummary[] = [
  {
    id: 'demo-chat-1',
    cardId: 'demo-card-1',
    title: '梅雨夜的铜铃声',
    openingId: 'primary',
    preview: '她把伞靠在门边，指尖还沾着雨水……',
    createdAt: Date.now() - 7200_000,
    updatedAt: Date.now() - 120_000,
    floors: 4,
  },
  {
    id: 'demo-chat-2',
    cardId: 'demo-card-1',
    title: '分支：停摆的挂钟',
    openingId: 'primary',
    preview: '墙上的旧摆钟停在三点十七分。',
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
      '梅雨季的雨丝斜斜打在青石板上，巷尾那盏昏黄的纸灯笼被风吹得轻轻晃动。\n\n林雾将陶壶从炭炉上提起，沸水落入白瓷盏，带起一缕温热的焙火香。*她听见门楣铜铃轻响，抬眼看向推门而入的来客。*\n\n「雨势渐大了，先喝口热茶暖暖手吧。今晚你想换什么故事？」',
    createdAt: Date.now() - 3600_000,
    variables: JSON.stringify({ stat_data: { 好感度: 42, 信任度: 35, 地点: '雨夜茶馆·大堂', 时间: '03:17' } }, null, 2),
    swipes: null,
    swipeId: 0,
  },
  {
    id: 102,
    chatId: 'demo-chat-1',
    seq: 1,
    role: 'user',
    content: '我收起还在滴水的黑伞，在靠窗的木桌旁坐下，把一枚发黑的黄铜怀表推到桌面中央。「这只表从昨晚起就停在三点十七分，我想知道它在旧城里到底代表什么。」',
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
      '林雾的目光在黄铜怀表上停顿了两秒，指尖轻轻拂过表盖边缘那道细密的刻痕。\n\n> 「三点十七分……」她声音放得很轻，像是怕惊动窗外雨幕里的什么东西。\n\n「这枚表不是普通钟表匠的手艺，内盖里应该刻着旧城档案馆的编号。*她为你斟满第二盏茶，琥珀色的茶汤在灯光下泛着微光。*」\n\n「如果你打算今夜去钟楼，最好在雾起之前动身。不过在那之前，你得先告诉我——这只表是谁交到你手里的？」',
    createdAt: Date.now() - 1200_000,
    variables: JSON.stringify({ stat_data: { 好感度: 48, 信任度: 44, 持有物品: ['黄铜怀表'], 地点: '雨夜茶馆·窗边', 时间: '03:17' } }, null, 2),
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
  activatedWorldBook: ['雨夜茶馆规矩', '旧城钟声异象'],
  userChars: 86,
  assistantChars: 342,
  worldBookEntries: [
    { index: 0, uid: 1, comment: '雨夜茶馆规矩', keys: ['茶馆', '规矩'], enabled: true, constant: true, activated: true },
    { index: 1, uid: 2, comment: '旧城钟声异象', keys: ['钟声', '三点十七分'], enabled: true, constant: false, activated: true },
    { index: 2, uid: 3, comment: '地下书库密道（未启用）', keys: ['书库', '密道'], enabled: false, constant: false, activated: false },
  ],
  messages: [
    { role: 'system', content: '你正在扮演林雾。保持克制、温润、有电影镜头感的中文叙事。\n【雨夜茶馆规矩】凡雨夜入馆者，须以一段未曾向人提起的往事换一壶热茶。' },
    { role: 'assistant', content: DEMO_MESSAGES[0].content },
    { role: 'user', content: DEMO_MESSAGES[1].content },
  ],
};

const DEMO_MEMORY: ChatMemory = {
  summaries: [
    { from: 1, to: 3, text: '梅雨夜，玩家携一枚停在 03:17 的黄铜怀表来到雨夜茶馆；林雾认出表壳刻痕与旧城档案馆有关，提议在雾起前动身去钟楼。' },
  ],
  tables: [],
  options: { at: 103, items: ['说明怀表来历', '追问旧城档案馆', '起身冒雨前往钟楼'] },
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
    姓名: '沈砚',
    身份: '旧城钟表匠',
    base_attributes: '力量:42; 敏捷:58; 体质:47; 智力:71; 感知:66; 魅力:38',
    special_attributes: '精密修复:78; 旧城人脉:61; 撒谎:23',
    随身物品: '黄铜放大镜、缺一枚齿轮的怀表',
  }],
  important_npc: [
    {
      row_id: '1', 姓名: '温迟', 性别: '女', 所在地点: '旧城档案馆地下二层', 在场状态: '在场',
      base_attributes: '力量:31; 敏捷:44; 体质:39; 智力:76; 感知:72; 魅力:55',
      special_attributes: '古文字辨识:81; 记忆回溯:47',
      人际关系: '沈砚:旧识兼债主',
    },
    {
      row_id: '2', 姓名: '林晚', 性别: '女', 所在地点: '钟楼顶层', 在场状态: '离场',
      base_attributes: '力量:22; 敏捷:69; 体质:35; 智力:53; 感知:80; 魅力:64',
      special_attributes: '潜行:74; 撬锁:58',
      人际关系: '沈砚:互相试探',
    },
  ],
  chronicle: [
    { row_id: '1', 编码索引: 'AM0001', 时间跨度: '2024-10-02 16:30 ~ 16:42', 概览: '雨夜进店委托修表', 纪要: '沈砚在闭市前接待一名湿透的客人，对方拿出一只倒着走的怀表。' },
    { row_id: '2', 编码索引: 'AM0002', 时间跨度: '2024-10-02 16:42 ~ 17:05', 概览: '拆表发现缺齿', 纪要: '拆开后盖发现缺一枚齿轮，内部刻有档案馆编号。' },
    { row_id: '3', 编码索引: 'AM0003', 时间跨度: '2024-10-02 17:05 ~ 17:20', 概览: '决定下档案馆', 纪要: '沈砚与温迟约定次日下档案馆地下二层核对编号。' },
  ],
};

export function isBrowserPreview(): boolean {
  if (typeof window === 'undefined') return false;
  const hasTauri = Boolean((window as unknown as { __TAURI_INTERNALS__?: unknown }).__TAURI_INTERNALS__);
  if (hasTauri) return false;
  return Boolean(import.meta.env?.DEV) || new URLSearchParams(window.location.search).get('preview') === '1';
}

export async function previewInvoke<T>(cmd: string, args?: Record<string, unknown>): Promise<T> {
  switch (cmd) {
    case 'list_cards': return DEMO_CARDS as unknown as T;
    case 'card_cover': return null as unknown as T;
    case 'read_card': return DEMO_CARD_DETAIL as unknown as T;
    case 'list_chats': return DEMO_CHATS as unknown as T;
    case 'recent_chats':
    case 'list_recent_chats': return DEMO_CHATS.map((c) => ({ ...c, cardName: DEMO_CARDS[0].name, preview: DEMO_MESSAGES.at(-1)?.content.slice(0, 60) ?? '' })) as unknown as T;
    case 'list_messages': {
      const from = args?.from;
      if (typeof from === 'number') {
        if (typeof args?.before === 'number') throw new Error('不能同时指定前向和后向分页');
        return DEMO_MESSAGES.filter((m) => m.chatId === args?.chatId && m.seq >= from).slice(0, Number(args?.limit ?? 80)) as unknown as T;
      }
      const messages = DEMO_MESSAGES.filter((m) => m.chatId === args?.chatId && (typeof args?.before !== 'number' || m.seq < args.before));
      return messages.slice(-Number(args?.limit ?? 80)) as unknown as T;
    }
    case 'search_messages': {
      const query = String(args?.query ?? '').trim().toLowerCase();
      return (query ? DEMO_MESSAGES.filter((m) => m.chatId === args?.chatId && m.content.toLowerCase().includes(query)).slice(0, 100) : []) as unknown as T;
    }
    case 'save_user_message': {
      const chatId = String(args?.chatId ?? '');
      const last = DEMO_MESSAGES.filter((m) => m.chatId === chatId).at(-1);
      const message: Message = { id: Date.now(), chatId, seq: (last?.seq ?? -1) + 1, role: 'user', content: String(args?.text ?? ''), createdAt: Date.now(), variables: null, swipes: null, swipeId: 0 };
      DEMO_MESSAGES.push(message);
      return message as unknown as T;
    }
    case 'generate': throw new Error('浏览器预览不连接模型');
    case 'list_profiles': return DEMO_PROFILES as unknown as T;
    case 'profile_key_present': return true as unknown as T;
    case 'media_key_present': return false as unknown as T;
    case 'settings_bundle': return { ...DEMO_SETTINGS } as unknown as T;
    case 'setting_set': {
      const k = String(args?.key ?? '');
      const v = args?.value;
      if (v == null) delete DEMO_SETTINGS[k];
      else DEMO_SETTINGS[k] = String(v);
      return undefined as unknown as T;
    }
    case 'usage_stats': return DEMO_USAGE as unknown as T;
    case 'preview_prompt': return DEMO_PREVIEW as unknown as T;
    case 'get_memory': return DEMO_MEMORY as unknown as T;
    case 'list_illustrations': return ([] as Illustration[]) as unknown as T;
    case 'list_all_illustrations': return [] as unknown as T;
    case 'list_gallery': return [] as unknown as T;
    case 'list_sheets': return [{ name: '默认表格', active: true, sheets: DEMO_SHEETS.length, labels: DEMO_SHEETS.map((s) => s.name), updatedAt: Date.now() }] as unknown as T;
    case 'sheet_detail': return DEMO_SHEETS as unknown as T;
    case 'get_table_data': return DEMO_TABLE_DATA as unknown as T;
    case 'dice_check': {
      const target = Number(args?.dc ?? 50);
      const roll = 1 + Math.floor(Math.random() * 100);
      const success = roll <= target;
      const tier = roll <= 5 ? '大成功' : roll >= 96 ? '大失败' : success ? '成功' : '失败';
      return {
        expression: '1d100', total: roll, rolls: [roll], kept: [roll], modifier: 0,
        dc: target, success, margin: target - roll, mode: String(args?.mode ?? '普通'), candidates: [],
        target, threshold: target, difficulty: String(args?.mode ?? '普通'), tier, grade: null, attribute: '', text: '',
      } as DiceCheck as unknown as T;
    }
    case 'list_presets': return [] as unknown as T;
    case 'list_plugins': return DEMO_PLUGINS as unknown as T;
    case 'list_ui_plugins': return [] as unknown as T;
    case 'list_plugin_contributions': return [] as unknown as T;
    case 'read_plugin_config': return { id: String(args?.id ?? ''), schema: [], values: {} } as unknown as T;
    case 'save_plugin_config': return { id: String(args?.id ?? ''), schema: [], values: args?.values ?? {} } as unknown as T;
    case 'set_plugin_slot_enabled': return [] as unknown as T;
    case 'list_plugin_commands': return [] as unknown as T;
    case 'run_plugin_command': return { handled: false, pluginName: '', output: null } as unknown as T;
    case 'plugin_before_send': return { text: String(args?.text ?? ''), cancelled: false, reply: null } as unknown as T;
    case 'plugin_notify_chat_open': return undefined as unknown as T;
    case 'list_styles': return [] as unknown as T;
    case 'list_image_styles': return [] as unknown as T;
    case 'list_writing_skills': return { catalog: [], enabled: [] } as unknown as T;
    case 'list_worldbooks': return [{ name: '旧城雨夜设定集', entries: 3 }] as unknown as T;
    case 'read_worldbook': return { name: '旧城雨夜设定集', entries: DEMO_CARD_DETAIL.book?.entries ?? [] } as unknown as T;
    case 'write_worldbook': {
      const name = String(args?.name ?? '新世界书');
      const entries = Array.isArray(args?.entries) ? args.entries : [];
      return { name, entries } as unknown as T;
    }
    case 'get_worldbook_binding': return demoWorldbookBinding(String(args?.cardId ?? '')) as unknown as T;
    case 'set_worldbook_binding': {
      const binding = args?.binding as WorldbookBinding;
      demoWorldbookBindings.set(String(args?.cardId ?? ''), binding);
      return binding as unknown as T;
    }
    case 'worldbook_usage': {
      const name = String(args?.name ?? '');
      const usage: WorldbookUsage = { name, cards: DEMO_CARDS.map((card) => {
        const binding = demoWorldbookBinding(card.id);
        return {
          cardId: card.id, cardName: card.name, primaryName: binding.primary ?? '',
          primary: binding.primary === name, additional: binding.additional.includes(name),
          chats: DEMO_CHATS.filter((chat) => chat.cardId === card.id),
        };
      }) };
      return usage as unknown as T;
    }
    case 'workbench_book_profile':
      return {
        profile: { name: String(args?.name ?? '旧城雨夜设定集'), enabled: true, model: 'DeepSeek', updatedAt: Date.now(), analysis: '', bookEdits: [], review: [] },
        entriesCount: 3,
        constantCount: 1,
        oldTags: [],
      } as unknown as T;
    case 'workbench_create_from_source': {
      const kind = String(args?.kind ?? 'worldbook');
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
        analysis: `目标：将输入素材拆分为分层世界书（1 条常驻总览 + 2 条按需触发）。\n红线：不篡改原素材事实，不跨条重复堆砌，不使用单字泛化关键词。\n验收：常驻预算受控、次关键词防误触生效、全部条目可逐条勾选采纳。`,
        webUsed,
        usedSkills: kind === 'card' ? ['card-design', 'opening-craft'] : ['worldbook-design'],
        entries,
        cardRaw: kind === 'card' ? { spec: 'chara_card_v2', spec_version: '2.0', data: { name, description: `${name} 角色设定`, personality: '冷静克制', scenario: '初遇舞台', first_mes: '雨幕低垂，远处的铜钟敲响第三声。他将半枚旧徽章推过木桌，停在灯光边缘，静静等待着来人的回应。', tags: ['工作台新建'] } } : null,
      } as unknown as T;
    }
    case 'import_card':
      return { id: `demo-${Date.now()}`, name: String((args?.raw as { data?: { name?: string } })?.data?.name ?? '新角色卡'), creator: 'Parink 工作台', tags: ['工作台新建'], version: '1.0', hasCover: false, updatedAt: Date.now() } as unknown as T;
    case 'workbench_trial_run':
      return {
        reply: '油灯在雨夜里微微晃动，他将半枚怀表往前推了半寸，指节在桌面轻敲三下，抬眼打量着门口的来人：“先坐，把伞靠在门外，再说你带着这只表来找我的理由。”',
        checks: [
          { id: 'reply_length', label: '正文有效（76 字）', pass: true },
          { id: 'no_hijack', label: '未替玩家抢话', pass: true },
          { id: 'tags_balanced', label: '标签闭合且无旧标签残留', pass: true },
        ],
        elapsedMs: 1420,
      } as unknown as T;
    case 'web_search_config': return { enabled: true, endpoint: '', maxResults: 8, region: 'zh-CN', timeoutSecs: 20, keyPresent: false } as unknown as T;
    case 'render_floors': return {} as unknown as T;
    case 'frame_context': return { data: {}, scripts: [] } as unknown as T;
    case 'acu_dice_state':
      return {
        characters: [{ name: '主角', stats: { 力量: 52, 敏捷: 68, 体质: 49, 智力: 74, 感知: 82, 魅力: 91 } }],
        suggestions: [
          { label: '借雨幕翻越后院矮墙，绕到茶馆侧窗窥探', command: '检定 敏捷 难度=困难', caption: '敏捷 · 困难', fixed: '' },
          { label: '不动声色细察柜台暗格与算盘刻痕', command: '检定 感知 难度=极难', caption: '感知 · 极难', fixed: '' },
          { label: '直接推门落座，点一壶陈年普洱试探掌柜', command: '无', caption: '无', fixed: '无' },
        ],
        results: [],
      } as unknown as T;
    case 'acu_dice_call': {
      const callArgs = (args?.args as Record<string, unknown> | undefined) ?? {};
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
      return `【检定】${label}（${diff}，目标≤${target}）：1d100=${roll} → ${pass ? tier : (roll >= 96 ? '大失败' : '失败')}` as unknown as T;
    }
    case 'get_log_config':
      return {
        enabled: true,
        categories: { llm: true, stage: true, tool: true, table: true, media: true, script: true, dice: true, ipc: false },
        maxEntries: 2000,
        maxBodyBytes: 65536,
        capturePayloads: true,
      } as unknown as T;
    case 'save_log_config':
      return (args?.config ?? {}) as unknown as T;
    case 'query_runtime_logs': {
      const now = Date.now();
      const all = [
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
      } as unknown as T;
    }
    case 'get_runtime_log_detail': {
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
          ? "UPDATE 主角 SET mood_state = '警惕' WHERE 姓名 = '林砚';"
          : '[#1 system | 2410 chars]\n你是互动叙事导演……\n\n[#2 user | 42 chars]\n推开茶馆侧门，借雨声细察柜台暗格。',
        outputText: isErr
          ? 'SQLite error: no such column: mood_state'
          : '<contents>细雨顺着檐角滑落，柜台深处那道微不可察的刻痕在煤油灯光下泛起暗色……</contents>',
        errorCode: isErr ? 'SQL_ERROR' : null,
        errorMessage: isErr ? 'SQLite error: no such column: mood_state' : null,
        errorAnalysis: isErr ? {
          code: 'SQL_ERROR',
          title: 'SQL / 记录表执行错误',
          rootCause: '记录表 SQL 语法错误、列名与当前表结构不一致，或违反主键/唯一约束。',
          locationHint: "UPDATE 主角 SET mood_state = '警惕' WHERE 姓名 = '林砚';",
          suggestion: '查看「输入」页中的 SQL 语句与实际表列名是否一致，或在工作台「表格」页核对 DDL 定义。',
          retryable: true,
        } : null,
        metaJson: JSON.stringify({ endpoint: 'https://api.deepseek.com/v1', tools: 4 }),
        createdAt: Date.now() - 5200,
      } as unknown as T;
    }
    case 'get_trace_logs': {
      const now = Date.now();
      return [
        { id: 101, traceId: 'gen-a1b2c3d4e5f6', category: 'stage', level: 'info', action: 'generate.plan', status: 'ok', summary: '构思完成（246 字）', model: 'deepseek-chat', durationMs: 1030, ttftMs: 420, createdAt: now - 10400 },
        { id: 102, traceId: 'gen-a1b2c3d4e5f6', category: 'tool', level: 'info', action: 'tool.search_book', status: 'ok', summary: '工具 search_book 返回 612 字', durationMs: 42, createdAt: now - 9200 },
        { id: 103, traceId: 'gen-a1b2c3d4e5f6', category: 'llm', level: 'info', action: 'generate.write', status: 'ok', summary: '正文生成完成（1284 字）', model: 'deepseek-chat', durationMs: 3910, ttftMs: 780, createdAt: now - 6800 },
        { id: 104, traceId: 'gen-a1b2c3d4e5f6', category: 'table', level: 'error', action: 'table.sql', status: 'error', summary: 'SQL 执行部分失败', model: 'deepseek-chat', durationMs: 1480, errorCode: 'SQL_ERROR', errorMessage: 'no such column: mood_state', createdAt: now - 5200 },
        { id: 105, traceId: 'gen-a1b2c3d4e5f6', category: 'stage', level: 'info', action: 'generate.turn', status: 'ok', summary: '本轮生成完成（楼层 #12）', model: 'deepseek-chat', durationMs: 6420, createdAt: now - 4000 },
      ] as unknown as T;
    }
    case 'clear_runtime_logs': return 0 as unknown as T;
    case 'export_runtime_logs': return 2048 as unknown as T;
    case 'list_rollback_snapshots': return [] as unknown as T;
    case 'inspect_backup':
      return {
        selection: null,
        cards: DEMO_CARDS.length,
        chats: DEMO_CHATS.length,
        messages: DEMO_MESSAGES.length,
        replacedChats: 0,
      } as unknown as T;
    case 'data_directory': return 'C:\\Users\\Demo\\AppData\\Roaming\\dev.gorp.GoRP' as unknown as T;
    default:
      return null as unknown as T;
  }
}
