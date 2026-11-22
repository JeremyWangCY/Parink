import type { CharacterCard } from '../types';

interface Script {
  findRegex?: string;
  find_regex?: string;
  replaceString?: string;
  replace_string?: string;
  placement?: number[];
  disabled?: boolean;
  enabled?: boolean;
  markdownOnly?: boolean;
  markdown_only?: boolean;
  promptOnly?: boolean;
  prompt_only?: boolean;
  minDepth?: number;
  min_depth?: number;
  maxDepth?: number;
  max_depth?: number;
  trimStrings?: string[];
  trim_strings?: string[];
}

export interface RegexMacros {
  userName?: string;
  charName?: string;
}

export type DisplaySegment =
  | { kind: 'text'; text: string }
  | { kind: 'html'; html: string };

/**
 * 显示侧人物卡正则（对齐 Kotlin `CardRegex.apply(..., display = true)`）：
 * - placement: 1 玩家输入，2 模型输出；
 * - promptOnly && !markdownOnly 时在显示侧跳过；
 * - minDepth / maxDepth 支持 `0`（只在最新一楼生效）；
 * - trimStrings 只裁捕获内容本身，不误伤无关正文；
 * - 支持 `{{user}}` / `{{char}}` 替换模板宏。
 */
export function displayText(
  card: CharacterCard | null,
  text: string,
  placement: 1 | 2,
  depth: number,
  macros?: RegexMacros,
  overrideScripts?: unknown[] | null,
): string {
  const scripts: Script[] = Array.isArray(overrideScripts)
    ? overrideScripts.filter((item): item is Script => Boolean(item && typeof item === 'object'))
    : readScripts(card);
  let out = text;
  for (const script of scripts) {
    if (script.disabled || script.enabled === false) continue;
    if (script.placement && !script.placement.includes(placement)) continue;
    const markdownOnly = bool(script.markdownOnly, script.markdown_only);
    const promptOnly = bool(script.promptOnly, script.prompt_only);
    if (promptOnly && !markdownOnly) continue;
    const min = optNumber(script.minDepth, script.min_depth);
    const max = optNumber(script.maxDepth, script.max_depth);
    if (min !== undefined && min >= 0 && depth < min) continue;
    if (max !== undefined && max >= 0 && depth > max) continue;
    const find = script.findRegex ?? script.find_regex;
    if (!find?.trim()) continue;
    let template = script.replaceString ?? script.replace_string ?? '';
    if (macros) {
      const user = macros.userName?.trim() || '你';
      const char = macros.charName ?? '';
      template = template
        .replace(/\{\{user\}\}/gi, user)
        .replace(/\{\{char\}\}/gi, char);
    }
    const regex = compileRegex(find);
    if (!regex) continue;
    const trims = (script.trimStrings ?? script.trim_strings ?? []).filter(Boolean);
    const trimValue = (val: string | undefined) => {
      let res = val ?? '';
      for (const trim of trims) {
        if (trim) res = res.split(trim).join('');
      }
      return res;
    };
    const tokenRe = /\$(\d+)|\$<([^>]+)>/g;
    const normTemplate = template.replace(/\{\{match\}\}/gi, '$0');
    const applyMatch = (matched: string, args: unknown[]): string => {
      // JS replace callback args: (match, ...captures, offset, string, [groups])
      const last = args[args.length - 1];
      const groups = (typeof last === 'object' && last !== null && !Array.isArray(last))
        ? (last as Record<string, string | undefined>)
        : undefined;
      const capEnd = groups ? args.length - 3 : args.length - 2;
      const captures = args.slice(0, Math.max(0, capEnd)) as Array<string | undefined>;
      return normTemplate.replace(tokenRe, (_tok, digits?: string, groupName?: string) => {
        if (digits !== undefined) {
          const idx = Number(digits);
          if (idx === 0) return trimValue(matched);
          return trimValue(captures[idx - 1]);
        }
        return trimValue(groupName ? groups?.[groupName] : undefined);
      });
    };
    try {
      out = out.replace(regex, (matched: string, ...args: unknown[]) => applyMatch(matched, args));
    } catch {
      // ignore invalid runtime regex execution
    }
  }
  return out;
}

const HTML_BLOCK_RE = /^[ \t]{0,3}<(div|details|section|article|aside|table|style|script|center|figure|svg|img|link|hr)(?=[\s>/])/i;
const VOID_TAGS = new Set(['img', 'link', 'hr']);
const SCRIPT_CLOSE_RE = /<\/script\s*>/i;
const COMMENT_RE = /<!--[\s\S]*?-->/g;
const CUSTOM_TAG_RE = /<\/?([A-Za-z][\w:-]*)(?:\s[^<>]*)?\/?>/g;
const INLINE_TAGS = new Set([
  'b', 'i', 'u', 's', 'em', 'strong', 'small', 'big', 'sub', 'sup',
  'del', 'ins', 'mark', 'span', 'font', 'a', 'br', 'code', 'q',
  'ruby', 'rt', 'rp', 'p',
]);
const BLOCK_OPEN_RE = /<(?:div|details|section|article|aside|table|style|center|figure|svg)(?=[\s>])/gi;
const BLOCK_CLOSE_RE = /<\/(?:div|details|section|article|aside|table|style|center|figure|svg)\s*>/gi;
const DOCUMENT_RE = /^\s*(?:<!doctype\s+html[^>]*>\s*)?<html[\s>][\s\S]*<\/html>\s*$/i;

function balance(line: string): number {
  const opens = line.match(BLOCK_OPEN_RE)?.length ?? 0;
  const closes = line.match(BLOCK_CLOSE_RE)?.length ?? 0;
  return opens - closes;
}

function isFencedHtml(content: string, info: string): boolean {
  const language = info.trim().split(/\s+/)[0]?.toLowerCase() ?? '';
  if (language === 'text') {
    return /^\s*(?:<!doctype\s+html\s*>\s*)?<html(?:\s[^<>]*?)?>[\s\S]*<\/html>\s*$/i.test(content) ||
      (/^\s*<body(?:\s[^<>]*?)?>[\s\S]*<\/body>\s*$/i.test(content) &&
        /<(?:script|iframe|object|embed)\b/i.test(content));
  }
  if (language.length > 0) return language === 'html' || language === 'htm';
  return /html>|<head>|<body/i.test(content);
}

/**
 * 把显示正文拆成普通正文与 HTML 块（对照 Kotlin `CardRegex.segments`）：
 * - 剔除 HTML 注释；
 * - 完整 HTML 文档 / html 围栏代码块 / 内联块级 HTML（`<div>`/`<style>`/`<script>` 等）进 `<CardFrame>`；
 * - 相邻的内联 HTML 块合并进同一段，未知自定义标签仅剥离尖括号保留内部字。
 */
export function splitDisplaySegments(text: string): DisplaySegment[] {
  const segments: DisplaySegment[] = [];
  let plain = '';
  let fence: { char: string; len: number } | null = null;
  let info = '';
  let fenced = '';
  let content = '';
  let block: string | null = null;
  let depth = 0;
  let inline = '';
  let merged = -1;

  const flush = () => {
    if (plain.trim().length > 0) {
      segments.push({ kind: 'text', text: plain.replace(/^\n+|\n+$/g, '') });
    }
    plain = '';
  };

  const emitInline = () => {
    const prev = merged >= 0 ? segments[merged] : undefined;
    if (plain.trim().length === 0 && merged === segments.length - 1 && prev?.kind === 'html') {
      segments[merged] = { kind: 'html', html: `${prev.html}\n${inline}` };
    } else {
      flush();
      segments.push({ kind: 'html', html: inline });
    }
    plain = '';
    merged = segments.length - 1;
    inline = '';
    block = null;
  };

  const source = text.replace(/\r\n?/g, '\n').replace(COMMENT_RE, '');
  if (DOCUMENT_RE.test(source)) {
    return [{ kind: 'html', html: source.trim() }];
  }

  for (const line of source.split('\n')) {
    if (block !== null) {
      inline += `${line}\n`;
      if (block === 'script') {
        if (SCRIPT_CLOSE_RE.test(line)) emitInline();
      } else {
        depth += balance(line);
        if (depth <= 0) emitInline();
      }
      continue;
    }

    if (fence === null) {
      const start = HTML_BLOCK_RE.exec(line);
      if (start) {
        const name = start[1].toLowerCase();
        inline = `${line}\n`;
        if (VOID_TAGS.has(name)) {
          emitInline();
        } else if (name === 'script') {
          if (SCRIPT_CLOSE_RE.test(line)) emitInline();
          else block = name;
        } else {
          block = name;
          depth = balance(line);
          if (depth <= 0) emitInline();
        }
        continue;
      }

      const opening = /^[ \t]{0,3}(`{3,}|~{3,})(.*)$/.exec(line);
      if (opening && !(opening[1][0] === '`' && opening[2].includes('`'))) {
        fence = { char: opening[1][0], len: opening[1].length };
        info = opening[2];
        fenced = `${line}\n`;
        content = '';
      } else {
        const bare = line.replace(CUSTOM_TAG_RE, (full, tagName: string) =>
          INLINE_TAGS.has(tagName.toLowerCase()) ? full : '',
        );
        if (bare.trim().length > 0 || line.trim().length === 0) {
          plain += `${bare}\n`;
        }
      }
      continue;
    }

    fenced += `${line}\n`;
    const closing = /^[ \t]{0,3}(`+|~+)[ \t]*(?:<\/[A-Za-z][\w:-]*>[ \t]*)*$/.exec(line);
    if (closing && closing[1][0] === fence.char && closing[1].length >= fence.len) {
      if (isFencedHtml(content, info)) {
        flush();
        segments.push({ kind: 'html', html: content });
      } else {
        plain += fenced;
      }
      fence = null;
      continue;
    }
    content += `${line}\n`;
  }

  if (fence !== null) plain += fenced;
  if (block !== null) emitInline();
  flush();
  return segments;
}

function readScripts(card: CharacterCard | null): Script[] {
  const extensions = card?.extensions as Record<string, unknown> | undefined;
  const scripts = extensions?.regex_scripts;
  return Array.isArray(scripts) ? scripts as Script[] : [];
}

function compileRegex(source: string): RegExp | null {
  const trimmed = source.trim();
  if (trimmed.startsWith('/') && trimmed.lastIndexOf('/') > 0) {
    const last = trimmed.lastIndexOf('/');
    const pattern = normalizeJsPattern(trimmed.slice(1, last));
    const flags = trimmed.slice(last + 1).replace(/[^dgimsuvy]/g, '');
    try { return new RegExp(pattern, flags); } catch { return null; }
  }
  try { return new RegExp(normalizeJsPattern(trimmed), 'g'); } catch { return null; }
}

function normalizeJsPattern(pattern: string): string {
  return pattern.replace(/\[\]/g, '(?!)');
}

function bool(camel?: boolean, snake?: boolean): boolean {
  return Boolean(camel ?? snake);
}

function optNumber(camel?: number, snake?: number): number | undefined {
  return camel ?? snake;
}
