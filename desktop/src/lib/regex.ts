import type { CharacterCard } from '../types';

interface Script {
  findRegex?: string;
  find_regex?: string;
  replaceString?: string;
  replace_string?: string;
  placement?: number[];
  disabled?: boolean;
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

export function displayText(card: CharacterCard | null, text: string, placement: 1 | 2, depth: number): string {
  const scripts = readScripts(card);
  let out = text;
  for (const script of scripts) {
    if (script.disabled) continue;
    if (script.placement && !script.placement.includes(placement)) continue;
    if (bool(script.promptOnly, script.prompt_only)) continue;
    const min = number(script.minDepth, script.min_depth);
    const max = number(script.maxDepth, script.max_depth);
    if (depth < min || (max > 0 && depth > max)) continue;
    const find = script.findRegex ?? script.find_regex;
    if (!find?.trim()) continue;
    const replacement = (script.replaceString ?? script.replace_string ?? '')
      .replace(/\{\{match\}\}/gi, '$&')
      .replace(/\$0/g, '$&');
    const regex = compileRegex(find);
    if (!regex) continue;
    const trims = script.trimStrings ?? script.trim_strings ?? [];
    let candidate = out;
    for (const trim of trims) if (trim) candidate = candidate.split(trim).join('');
    out = candidate.replace(regex, replacement);
    for (const trim of trims) if (trim) out = out.split(trim).join('');
  }
  return out;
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
  try { return new RegExp(normalizeJsPattern(trimmed)); } catch { return null; }
}

function normalizeJsPattern(pattern: string): string {
  return pattern.replace(/\[\]/g, '[]');
}

function bool(camel?: boolean, snake?: boolean): boolean {
  return Boolean(camel ?? snake);
}
function number(camel?: number, snake?: number): number {
  return camel ?? snake ?? 0;
}
