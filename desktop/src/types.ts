export interface CardSummary {
  id: string;
  name: string;
  creator: string;
  tags: string[];
  hasCover: boolean;
  sourceSha256: string;
  cardSha256: string;
  importedAt: number;
  updatedAt: number;
}

export interface Opening { id: string; text: string }
export interface WorldEntry {
  id: number | null; comment: string; keys: string[]; secondaryKeys: string[];
  content: string; enabled: boolean; constant: boolean; selective: boolean;
  insertionOrder: number; position: string; raw?: Record<string, unknown>;
}
export interface CharacterBook { name: string; entries: WorldEntry[]; scanDepth: number; tokenBudget: number; recursive: boolean }
export interface WorldbookSummary { name: string; entries: number }
export interface WorldbookDetail { name: string; entries: WorldEntry[] }
/** 与 Kotlin Worldbooks.Binding 一致，不新增字段。 */
export interface WorldbookBinding { primary: string | null; additional: string[] }
export interface WorldbookUsageCard {
  cardId: string; cardName: string; primaryName: string;
  primary: boolean; additional: boolean; chats: ChatSummary[];
}
export interface WorldbookUsage { name: string; cards: WorldbookUsageCard[] }
export interface CharacterCard {
  raw: unknown; spec: string; name: string; description: string; personality: string;
  scenario: string; firstMes: string; mesExample: string; systemPrompt: string;
  postHistoryInstructions: string; creatorNotes: string; creator: string;
  characterVersion: string; tags: string[]; alternateGreetings: string[];
  book: CharacterBook | null; extensions?: Record<string, unknown>;
}

export interface ChatSummary {
  id: string; cardId: string; title: string; openingId: string;
  createdAt: number; updatedAt: number; preview: string | null; floors: number;
}

export interface Message {
  id: number; chatId: string; seq: number; role: 'user' | 'assistant' | 'opening';
  content: string; createdAt: number; variables: string | null;
  swipes: string | null; swipeId: number;
}

export interface ModelProfile {
  id: string; name: string; kind: string; endpoint: string; model: string;
  temperature: number; maxTokens: number; updatedAt: number;
  serviceId?: string; serviceName?: string; size?: string; style?: string; voice?: string;
  reasoning?: string | null; contextSize?: number;
}

export interface GenerationEvent {
  chatId: string; generationId: string; phase: 'running' | 'done' | 'cancelled' | 'error';
  text: string; error: string | null;
}

export interface Sampling {
  temperature: number | null; topP: number | null; topK: number | null;
  frequencyPenalty: number | null; presencePenalty: number | null; maxTokens: number | null;
}
export interface PromptItem {
  identifier: string; name: string; role: string; content: string; marker: boolean;
  enabled: boolean; position: number; depth: number; order: number;
}
export interface Preset {
  name: string; prompts: PromptItem[]; sampling: Sampling; wiFormat: string;
  scenarioFormat: string; personalityFormat: string; newChatPrompt: string;
  newExampleChatPrompt: string; squash: boolean; raw: unknown;
}
export interface PresetListEntry {
  name: string; active: boolean; enabled: number; total: number; updatedAt: number;
}
export interface SheetColumn {
  name: string; label: string; notNull: boolean; unique: boolean; integer: boolean;
}
export interface SheetSchema {
  table: string; label: string; columns: SheetColumn[]; maxRows: number | null;
}
/** 与 Kotlin `SheetExport` 对齐的蓝灯 / 绿灯设置；旧模板没有时由前端按 keyed/index 回退。 */
export interface SheetExport {
  inject: boolean; split: boolean; name: string; keywords: string[];
  index: string[]; indexName: string; template: string; indexTemplate: string;
  activeColumn: string | null; activeValues: string[];
}
export interface Sheet {
  name: string; ddl: string; note: string; examples: string;
  periodic: boolean; frequency?: number; keyed: boolean; index: string[]; export: SheetExport | null;
  schema: SheetSchema | null;
}
export interface SheetListEntry {
  name: string; active: boolean; sheets: number; labels: string[]; updatedAt: number;
}
export type TableRow = Record<string, string>;
export type TableData = Record<string, TableRow[]>;
/** 单表重填结果；before/after 只包含被点的那张表，data 是整份最新表数据。 */
export interface SheetRefillResult {
  sheet: string; messageId: number; changed: number; failures: string[]; sql: string;
  before: TableRow[]; after: TableRow[]; data: TableData;
}
export interface MemorySummary { from: number; to: number; text: string }
export interface TableSnapshot { at: number; data: TableData }
export interface DiceResult {
  chatId?: string; expression: string; total: number; rolls: number[];
  kept: number[]; modifier: number; at?: number;
}
export interface ChatMemory {
  summaries: MemorySummary[]; tables: TableSnapshot[];
  options: { at: number; items: string[] } | null;
  script: { at: number; offset: number }[];
}
export interface DocumentSummary { kind: string; id: string; name: string; updatedAt: number }
export interface WorldBookPreviewEntry {
  index: number;
  uid?: number | null;
  comment: string;
  keys: string[];
  enabled: boolean;
  constant: boolean;
  activated: boolean;
}

export interface PromptPreview {
  messages: { role: string; content: string }[];
  tokens: number;
  activatedWorldBook: string[];
  userChars?: number;
  assistantChars?: number;
  worldBookEntries?: WorldBookPreviewEntry[];
}

export interface DiceCheck {
  expression: string; total: number; rolls: number[]; kept: number[]; modifier: number;
  dc: number; success: boolean; margin: number; mode: string; candidates: DiceResult[];
  // COC 1d100 档位字段（后端 dice_check 新增，旧记录可能缺省）。
  target?: number; threshold?: number; difficulty?: string;
  tier?: string | null; grade?: string | null; text?: string; attribute?: string;
}
export interface DiceOpposed { left: DiceCheck; right: DiceCheck; winner: string; margin: number }
export interface DiceStat { expression: string; count: number; average: number; high: number; low: number }
export interface StoryThread { id: string; title: string; status: string; note: string; next: string }
export interface StoryClue { id: string; title: string; detail: string; state: string }
export interface StoryState { threads: StoryThread[]; clues: StoryClue[]; options: string[] }
export interface DiffLine { line: number; before: string; after: string }
export interface ReviewFix { find: string; replace: string }
export interface ReviewRecord {
  messageId: number; chatId: string; original: string; revised: string;
  score: number | null; issues: string[]; fixes: ReviewFix[]; applied: number; at: number; model: string;
}
export interface CardGuidance { plan: string; write: string; update: string; summary: string }
/** 验收结论：fixed=程序固定项 / added=模型追加项 / rejected=被拒项。 */
export interface ReviewItem {
  item: string; pass: boolean; note: string; source: 'fixed' | 'added' | 'rejected'; id?: string;
}
export interface RejectedItem { item: string; reason: string }
/** 单步状态：running / success / degraded / failed。 */
export interface StepStatus {
  id: string; label: string; state: 'running' | 'success' | 'degraded' | 'failed';
  reason?: string | null; attempts: number;
}
export interface CardProfile {
  analysis: string; contract: Record<string, unknown>; guidance: CardGuidance;
  sheets: Sheet[] | null; regex: unknown; book: unknown; openings: Record<string, string>;
  review: ReviewItem[]; model: string; updatedAt: number; customs: string[];
  acceptAdded: string[]; acceptRejected: RejectedItem[]; stepStatuses: StepStatus[];
}
export interface WorkbenchResult {
  profile: CardProfile; step: string; output: string;
  /** 本轮降级（重试用尽仍失败、沿用旧值）的步骤 id。 */
  degraded?: string[];
  /** 本轮实际跑过的步骤 id；续跑时已完成的步骤不在其中。 */
  ran?: string[];
}
export interface WorkbenchExternalDraft {
  kind: 'worldbook' | 'card';
  name: string;
  analysis: string;
  webUsed: boolean;
  usedSkills?: string[];
  entries: WorldEntry[];
  cardRaw?: Record<string, unknown> | null;
}
export interface SheetWorkbenchDraft {
  name: string;
  analysis: string;
  sheets: Sheet[];
}
export interface WorkbenchTrialCheck {
  id: string;
  label: string;
  pass: boolean;
}
export interface WorkbenchTrialResult {
  reply: string;
  checks: WorkbenchTrialCheck[];
  elapsedMs: number;
}
export interface Inventory { kind: string; facts: string[]; markers: string[]; entries: number; openings: number; regex: number }
export interface Illustration {
  id: string; prompt: string; negative: string; model: string; floor: number | null;
  slot: number; createdAt: number; seed: number | null; characters: unknown[];
  block: number | null; anchor: string | null; messageId: number | null; slotId: string; selected: boolean;
}

// ---- 插图后端家族（对齐 core imagegen::ImageFamily）----
export type ImageFamily = 'novelai' | 'sd' | 'natural';

export interface ImagePreset {
  name: string;
  positive: string;
  negative: string;
  size?: string;
  family?: ImageFamily | null;
}

export interface ImagePresetMatch {
  preset: ImagePreset;
  available: boolean;
  reason: string | null;
}
export interface WritingSkill {
  name: string; description: string; body: string; builtin: boolean; stage: string;

}
// ---- Round B 冻结契约（编排者维护，勿改）----
export type Person = 'first' | 'second' | 'third';
export type HijackMode = 'forbid' | 'allow';

export interface StageModels {
  plan?: string | null;
  write?: string | null;
  update?: string | null;
  review?: string | null;
  image?: string | null;
}

export interface StageSkills {
  plan?: string[] | null;
  write?: string[] | null;
  update?: string[] | null;
  review?: string[] | null;
  image?: string[] | null;
}

export interface CardSettings {
  window?: number | null;
  wordsMin?: number | null;
  wordsMax?: number | null;
  person?: Person | null;
  hijack?: HijackMode | null;
  paraphrase?: HijackMode | null;
  options?: boolean | null;
  proseOptions?: boolean | null;
  checks?: boolean | null;
  temperature?: number | null;
  maxTokens?: number | null;
  summaryEvery?: number | null;
  frequencies?: Record<string, number>;
  autoIllustrate?: boolean | null;
  profile?: boolean | null;
  imageProfile?: string | null;
  imageStyle?: string | null;
  imageBudget?: number | null;
  imageSeed?: boolean | null;
  appearances?: Record<string, string>;
  stageSkills?: StageSkills;
  script?: string | null;
  scriptStep?: number | null;
  stageModels?: StageModels;
}

export interface AcuDiceSuggestion {
  label: string;
  command: string;
  caption: string;
  fixed: string | null;
  unknownDifficulty: string | null;
  error: string | null;
}

export interface AcuDiceHistoryEntry {
  historyType: 'roll' | 'check' | 'contest' | 'fixed';
  timestamp: number;
  summary: string;
  [key: string]: unknown;
}

export interface AcuDiceState {
  roster: string[];
  attributesByCharacter: Record<string, Record<string, number>>;
  sourcesByCharacter: Record<string, Record<string, string>>;
  tableNames: string[];
  describe: string;
  hasTables: boolean;
  hasMvu: boolean;
  suggestions: AcuDiceSuggestion[];
  options: string[];
  tableChips: string[];
  history: AcuDiceHistoryEntry[];
  pendingCount: number;
}

export interface PlotThread {
  id: number;
  text: string;
  opened: number;
  payoff: string;
  closed?: number | null;
}

export interface DebugReport {
  cause: string;
  diagnosis: string;
  fix: string;
  regex?: unknown[] | null;
  calls?: string[];
}

export interface UsageRecord {
  at: number; chatId: string; stage: string; model: string;
  inputTokens: number; cachedTokens: number; outputTokens: number;
  millis: number; firstTokenMillis: number; toolCalls: number;
  costUsd?: number | null;
}

export interface UsageTotals {
  inputTokens: number; cachedTokens: number; outputTokens: number;
  calls: number; millis: number; toolCalls: number;
  firstTokenMillis?: number;
  cacheHitPct?: number;
  estimatedCostUsd?: number;
}

export interface UsageStageTotals {
  stage: string;
  calls: number;
  inputTokens: number;
  cachedTokens: number;
  outputTokens: number;
  millis: number;
  firstTokenMillis: number;
  toolCalls: number;
  costUsd: number;
}

export interface UsageSummary {
  rounds: UsageRecord[];
  totals: UsageTotals;
  byStage?: UsageStageTotals[];
}

export interface GalleryGroup {
  chatId: string; chatTitle: string; cardName: string; illustrations: Illustration[];
}

// ---- 选择性导出（core backup.rs，camelCase）----
export interface BackupPreview {
  selection: ExportSelection | null;
  cards: number;
  chats: number;
  messages: number;
  replacedChats: number;
}

export interface ExportSelection {
  settings: boolean; texts: boolean; illustrations: boolean; api: boolean; cards: boolean;
}
export interface ExportSectionReport { selected: boolean; entries: number; bytes: number }
export interface ExportReport {
  settings: ExportSectionReport; texts: ExportSectionReport; illustrations: ExportSectionReport;
  api: ExportSectionReport; cards: ExportSectionReport; entries: number; bytes: number;
}

// ---- 内置联网搜索插件（web-search）----
export interface WebSearchConfig {
  enabled: boolean;
  endpoint: string;
  maxResults: number;
  region: string;
  timeoutSecs: number;
  keyPresent: boolean;
}
export interface WebSearchConfigPayload {
  endpoint?: string;
  maxResults?: number;
  region?: string;
  timeoutSecs?: number;
  apiKey?: string;
}

export interface RollbackSnapshotSummary {
  id: string;
  chatId: string;
  createdAt: number;
  keepThroughSeq: number;
  beforeMessageCount: number;
  afterMessageCount: number;
  preview: string;
}

// ---- CardFrames / TavernHelper 脚本层（core card_frames.rs）----
export interface ScriptLayerScript {
  name: string;
  code: string;
  buttons: string[];
}
export interface FrameRuntime {
  scripts: string[];
  layer: string;
}
export interface FrameContext {
  data: Record<string, unknown>;
  scripts: ScriptLayerScript[];
  displayRegexScripts?: Record<string, unknown>[];
}

export interface PanelListItem {
  title: string;
  subtitle: string;
  badge: string;
  actionId?: string | null;
}

export interface PanelKeyValueItem {
  label: string;
  value: string;
  tone?: string;
}

export interface PanelStepItem {
  label: string;
  status: 'done' | 'current' | 'todo' | 'failed' | string;
  detail?: string;
}

export interface PluginStaticEffect {
  type: 'insert' | 'command' | 'open' | 'copy' | 'toast' | string;
  text?: string;
  target?: string;
  command?: string;
}

export interface PluginSlotAction {
  id: string;
  label: string;
  icon?: string;
  panel?: string | null;
  effect?: PluginStaticEffect | null;
}

export interface PluginStripSpec {
  id: string;
  text?: string;
  icon?: string;
  panel?: string | null;
}

export interface PluginPanelSpec {
  id: string;
  title: string;
  icon?: string;
  placement?: string[];
}

export interface PluginTurnNoteSpec {
  id: string;
  label?: string;
}

export interface PluginContributes {
  composerActions: PluginSlotAction[];
  composerStrip: PluginStripSpec[];
  composerTools: PluginSlotAction[];
  messageActions: PluginSlotAction[];
  sessionActions: PluginSlotAction[];
  turnNote: PluginTurnNoteSpec[];
  panels: PluginPanelSpec[];
}

export interface PluginContributionBundle {
  pluginId: string;
  pluginName: string;
  contributes: PluginContributes;
  disabledSlots: string[];
}

export type PanelNode =
  | { type: 'text'; text: string; style: string }
  | { type: 'button'; id: string; label: string }
  | { type: 'input'; id: string; label: string; value: string; lines: number }
  | { type: 'toggle'; id: string; label: string; value: boolean }
  | { type: 'select'; id: string; label: string; options: string[]; value: string }
  | { type: 'badge'; text: string; tone: string }
  | { type: 'progress'; label: string; value: number; max: number }
  | { type: 'slider'; id: string; label: string; value: number; min: number; max: number; step: number }
  | { type: 'number'; id: string; label: string; value: number; min?: number | null; max?: number | null; step?: number | null }
  | { type: 'image'; src: string; alt: string; caption: string }
  | { type: 'metric'; label: string; value: string; tone: string; caption: string }
  | { type: 'keyValue'; items: PanelKeyValueItem[] }
  | { type: 'callout'; text: string; tone: string }
  | { type: 'table'; columns: string[]; rows: string[][] }
  | { type: 'steps'; items: PanelStepItem[] }
  | { type: 'confirm'; id: string; label: string; confirmLabel: string; cancelLabel: string }
  | { type: 'card'; title: string; subtitle: string; children: PanelNode[] }
  | { type: 'list'; items: PanelListItem[] }
  | { type: 'row'; children: PanelNode[] }
  | { type: 'column'; children: PanelNode[] }
  | { type: 'divider' };

export interface PluginCommandSpec {
  name: string;
  description: string;
  usage: string;
  pluginId: string;
  pluginName: string;
}

export interface PluginCommandResult {
  handled: boolean;
  pluginName: string;
  output?: string | null;
}

export interface BeforeSendOutcome {
  text: string;
  cancelled: boolean;
  reply?: string | null;
}

export interface PluginConfigField {
  key: string;
  label: string;
  type: 'text' | 'number' | 'toggle' | 'select' | 'textarea' | string;
  default?: unknown;
  options?: string[];
  description?: string;
}

export interface PluginConfigBundle {
  id: string;
  schema: PluginConfigField[];
  values: Record<string, unknown>;
}

export interface PluginSourcePreview {
  source: string;
  id: string;
  name: string;
  version: string;
  description: string;
  permissions: string[];
  hooks: string[];
  hosts: string[];
  tools: string[];
  commands?: string[];
}

export interface PresetProfile {
  name: string;
  enabled: boolean;
  model: string;
  updatedAt: number;
  analysis: string;
  promptEdits: Array<Record<string, unknown>>;
  regexEdits: Array<Record<string, unknown>>;
  review: ReviewItem[];
}

export interface PresetWorkbenchState {
  profile: PresetProfile;
  promptsCount: number;
  regexCount: number;
  oldTags: string[];
}

export interface WorldbookProfile {
  name: string;
  enabled: boolean;
  model: string;
  updatedAt: number;
  analysis: string;
  bookEdits: Array<Record<string, unknown>>;
  review: ReviewItem[];
}

export interface WorldbookWorkbenchState {
  profile: WorldbookProfile;
  entriesCount: number;
  constantCount: number;
  oldTags: string[];
}

// ---- 运行日志与诊断中心 ----

export type LogCategory = 'llm' | 'stage' | 'tool' | 'table' | 'media' | 'script' | 'dice' | 'ipc';
export type LogLevel = 'info' | 'warn' | 'error';

export interface RuntimeLogConfig {
  enabled: boolean;
  categories: Record<string, boolean>;
  maxEntries: number;
  maxBodyBytes: number;
  capturePayloads: boolean;
}

export interface ErrorAnalysis {
  code: string;
  title: string;
  rootCause: string;
  locationHint?: string | null;
  suggestion: string;
  retryable: boolean;
}

export interface RuntimeLogSummary {
  id: number;
  traceId: string;
  parentId?: number | null;
  category: string;
  level: LogLevel;
  action: string;
  status: string;
  summary: string;
  chatId?: string | null;
  cardId?: string | null;
  messageId?: number | null;
  model?: string | null;
  durationMs: number;
  ttftMs?: number | null;
  tokensIn?: number | null;
  tokensOut?: number | null;
  httpStatus?: number | null;
  errorCode?: string | null;
  errorMessage?: string | null;
  hasInput: boolean;
  hasOutput: boolean;
  createdAt: number;
}

export interface RuntimeLogEntry extends Omit<RuntimeLogSummary, 'hasInput' | 'hasOutput'> {
  inputText?: string | null;
  outputText?: string | null;
  errorAnalysis?: ErrorAnalysis | null;
  metaJson?: string | null;
}

export interface RuntimeLogQuery {
  categories?: string[];
  level?: string;
  errorCode?: string;
  search?: string;
  traceId?: string;
  chatId?: string;
  minDurationMs?: number;
  sortBy?: 'time' | 'duration';
  limit?: number;
  offset?: number;
}

export interface RuntimeLogErrorBucket {
  code: string;
  title: string;
  count: number;
}

export interface RuntimeLogStats {
  total: number;
  errorCount: number;
  warnCount: number;
  avgDurationMs: number;
  p95DurationMs: number;
  maxDurationMs: number;
  errorBuckets: RuntimeLogErrorBucket[];
}

export interface RuntimeLogPage {
  items: RuntimeLogSummary[];
  total: number;
  stats: RuntimeLogStats;
}
