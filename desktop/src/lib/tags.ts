/**
 * 回复标签语义解析（对齐契约第 6 节与 Kotlin `chat/Tags.kt`）。
 *
 * Parink 统一标签：`<contents>` 正文、`<thinkings>` 思考、`<plans>` 构思、
 * `<summarys>` 总结/前情提要、`<status>` 状态栏、`<options>` 行动选项；
 * 同时向下兼容 `<content>`/`<think>`/`<plan>`/`<recap>` 及常见旧写法别名。
 * 规则：各结构块取首个闭合块；未闭合标签按纯文本留在正文；`<contents>`/`<content>` 存在时正文只取块内，
 * 块外散字并回正文末尾；选项行支持 `1.` `-` `*` 等前缀与 `<option>` 子标签。
 */

export type ReplyTags = {
  content: string;            // <contents> 正文（缺标签则整段）
  options: string[];          // <options> 内每行/每个 <option>
  status: string | null;      // <status>
  recap: string | null;       // <summarys> / <recap>
  think: string | null;       // <thinkings> / <think>
  plan: string | null;        // <plans> / <plan>（构思）
};

/** 统一标签名 → 兼容旧写法别名（长名在前避免前缀误吃）。 */
const ALIASES: Record<string, string[]> = {
  content: ['contents', 'game_content', 'content', 'game', 'story', 'main_text', 'maintext', '正文'],
  options: ['options', 'choice', 'choices', 'act_options', 'actions'],
  status: ['status', 'statuses', 'statusbar', 'status_bar', '状态栏'],
  recap: ['summarys', 'summaries', 'summary', 'recap', 'summarization', 'current_event', '小总结'],
  think: ['thinkings', 'think_nya~', 'konatan_planning~', 'Chain_of_Thought', 'thinking', 'reasoning', 'cot', 'think'],
  plan: ['plans', 'plan', 'plot', 'background', 'advice'],
  // 协议外的元信息块与变量/表格指令块：不暴露字段，解析后从正文兜底剔除（逐层一致）。
  disclaimer: ['disclaimer', 'safety_check', 'guifan', 'UpdateVariable', 'JSONPatch', 'tableEdit', 'table_edit'],
};

const KNOWN_BLOCKS = ['content', 'options', 'status', 'recap', 'think', 'plan', 'disclaimer'];

/** 选项行前缀：编号、项目符号、字母序号、「选项一：」、<option> 子标签。 */
const OPTION_PREFIX = /^(?:[-*+•>]\s*|\d{1,2}[.、)）:：]\s*|[A-Da-d][.、)）:：]\s*|选项\s*[一二三四五六七八九十\d]+\s*[:：.、]?\s*|<option(?:\s[^<>]*)?>)+/;

function escapeRegExp(source: string): string {
  return source.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function namesPattern(tag: string): string {
  return ALIASES[tag]
    .map(escapeRegExp)
    .sort((left, right) => right.length - left.length)
    .join('|');
}

function blockRegex(tag: string, global: boolean): RegExp {
  const alt = namesPattern(tag);
  const open = `<(?:${alt})(?:\\s[^<>]*)?>`;
  const close = `</(?:${alt})\\s*>`;
  return new RegExp(`${open}[\\s\\S]*?${close}`, global ? 'gi' : 'i');
}

function openCloseRegex(tag: string): RegExp {
  const alt = namesPattern(tag);
  return new RegExp(`</?(?:${alt})(?:\\s[^<>]*)?>`, 'gi');
}

/** 取首个闭合块的内部文本；没有闭合块返回 null（未闭合标签按纯文本处理）。 */
function firstClosedBlock(raw: string, tag: string): { inner: string; start: number; end: number } | null {
  const match = blockRegex(tag, false).exec(raw);
  if (!match) return null;
  const openMatch = /^<[^<>]*>/.exec(match[0]);
  const closeMatch = /<\/[^<>]*>$/.exec(match[0]);
  if (!openMatch || !closeMatch) return null;
  const innerStart = match.index + openMatch[0].length;
  const innerEnd = match.index + match[0].length - closeMatch[0].length;
  return { inner: raw.slice(innerStart, innerEnd), start: match.index, end: match.index + match[0].length };
}

/** 取全部闭合块的内部文本（content 多块按顺序接起来，对齐 Kotlin Tags.content）。 */
function allClosedBlocks(raw: string, tag: string): string[] {
  const result: string[] = [];
  const regex = blockRegex(tag, true);
  for (const match of raw.matchAll(regex)) {
    const matchIndex = match.index ?? 0;
    const openMatch = /^<[^<>]*>/.exec(match[0]);
    const closeMatch = /<\/[^<>]*>$/.exec(match[0]);
    if (!openMatch || !closeMatch) continue;
    result.push(raw.slice(matchIndex + openMatch[0].length, matchIndex + match[0].length - closeMatch[0].length));
  }
  return result;
}

function parseOptionLine(rawLine: string): string {
  let line = rawLine
    .replace(/<\/option\s*>/gi, '')
    .replace(/<option(?:\s[^<>]*)?>/gi, '')
    .trim();
  line = line.replace(OPTION_PREFIX, '').trim();
  return line;
}

function parseOptions(inner: string): string[] {
  // 先按 </option> 切段（兼容行内并列写法），再按换行兜底。
  const segments = inner.split(/<\/option\s*>/i).flatMap((segment) => segment.split(/\r?\n/));
  const options: string[] = [];
  for (const segment of segments) {
    const cleaned = parseOptionLine(segment);
    if (cleaned) options.push(cleaned);
  }
  return [...new Set(options.filter((item) => item.length <= 120))].slice(0, 6);
}

function collapseBlankLines(text: string): string {
  return text.replace(/[ \t]*\r?\n{3,}/g, '\n\n').trim();
}

export function parseReplyTags(raw: string): ReplyTags {
  // 先保护 HTML <details>...</details> 块，避免里面的 <summary> 被当成 recap 剥离（导致页面渲染成空「▶ 详情」）。
  const detailsSlots: string[] = [];
  const source = (raw ?? '').replace(/<details\b[^>]*>[\s\S]*?<\/details\s*>/gi, (match) => {
    const idx = detailsSlots.length;
    detailsSlots.push(match);
    return `__PARINK_DETAILS_${idx}__`;
  });
  const restoreDetails = (text: string) =>
    detailsSlots.length === 0
      ? text
      : text.replace(/__PARINK_DETAILS_(\d+)__/g, (_, i) => detailsSlots[Number(i)] ?? '');

  const contentBlocks: string[] = [];
  let options: string[] = [];
  let status: string | null = null;
  let recap: string | null = null;
  let think: string | null = null;
  let plan: string | null = null;

  // 所有已闭合的识别块，从“块外散字”中整体剔除。
  let outside = source;
  for (const tag of KNOWN_BLOCKS) outside = outside.replace(blockRegex(tag, true), '');

  for (const inner of allClosedBlocks(source, 'content')) {
    const trimmed = inner.trim();
    if (trimmed) contentBlocks.push(trimmed);
  }

  const optionsBlock = firstClosedBlock(source, 'options');
  if (optionsBlock) options = parseOptions(optionsBlock.inner);

  const statusBlock = firstClosedBlock(source, 'status');
  if (statusBlock) status = restoreDetails(statusBlock.inner.trim()) || null;

  const recapBlock = firstClosedBlock(source, 'recap');
  if (recapBlock) recap = restoreDetails(recapBlock.inner.trim()) || null;

  const thinkBlock = firstClosedBlock(source, 'think');
  if (thinkBlock) think = restoreDetails(thinkBlock.inner.trim()) || null;

  const planBlock = firstClosedBlock(source, 'plan');
  if (planBlock) plan = restoreDetails(planBlock.inner.trim()) || null;

  const scattered = collapseBlankLines(stripBareTags(outside));
  let content: string;
  if (contentBlocks.length > 0) {
    content = contentBlocks.filter(Boolean).join('\n\n');
    if (scattered) content = content ? `${content}\n\n${scattered}` : scattered;
  } else {
    content = scattered;
  }
  content = collapseBlankLines(content.replace(blockRegex('disclaimer', true), ''));
  content = restoreDetails(content);

  return { content, options, status, recap, think, plan };
}

/** 清掉残留的裸开/闭标签（未闭合块里的标签符号不删，整段留给正文）。 */
function stripBareTags(text: string): string {
  let out = text;
  for (const tag of KNOWN_BLOCKS) out = out.replace(openCloseRegex(tag), '');
  return out;
}
