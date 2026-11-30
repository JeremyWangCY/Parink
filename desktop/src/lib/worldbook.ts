import type { CharacterCard, ChatSummary, WorldEntry, WorldbookBinding, WorldbookUsageCard } from '../types';

export const emptyBinding = (): WorldbookBinding => ({ primary: null, additional: [] });

/** 解析磁盘/后端 Binding；未知或旧值安全退化为 Kotlin 默认值。 */
export function parseBinding(value: unknown): WorldbookBinding {
  if (!value || typeof value !== 'object') return emptyBinding();
  const source = value as { primary?: unknown; additional?: unknown };
  const primary = typeof source.primary === 'string' && source.primary.trim()
    ? source.primary.trim()
    : null;
  const additional = Array.isArray(source.additional)
    ? [...new Set(source.additional.filter((item): item is string => typeof item === 'string' && item.trim() !== '').map((item) => item.trim()))]
    : [];
  return { primary, additional };
}

/** 统一去重并去掉空名字；保留 primary，不改变字段模型。 */
export function serializeBinding(binding: WorldbookBinding): WorldbookBinding {
  return parseBinding(binding);
}

export function bindingJson(binding: WorldbookBinding): string {
  return JSON.stringify(serializeBinding(binding));
}

/** Kotlin `toggleBook`：只增删 additional，primary 保持不变。 */
export function toggleAdditional(binding: WorldbookBinding, name: string): WorldbookBinding {
  const current = serializeBinding(binding);
  const additional = current.additional.includes(name)
    ? current.additional.filter((item) => item !== name)
    : [...current.additional, name];
  return { ...current, additional };
}

/** 卡片主世界书默认名字：binding.primary → 内置书名 → 卡名。 */
export function primaryName(binding: WorldbookBinding, card: Pick<CharacterCard, 'name' | 'book'>): string {
  return serializeBinding(binding).primary
    || card.book?.name?.trim()
    || card.name;
}

export type BindingRole = 'primary' | 'additional' | null;

export function bindingRole(binding: WorldbookBinding, card: Pick<CharacterCard, 'name' | 'book'>, book: string): BindingRole {
  const normalized = serializeBinding(binding);
  if (primaryName(normalized, card) === book) return 'primary';
  return normalized.additional.includes(book) ? 'additional' : null;
}

export function isBookBound(binding: WorldbookBinding, card: Pick<CharacterCard, 'name' | 'book'>, book: string): boolean {
  return bindingRole(binding, card, book) !== null;
}

export function chatsForCard(chats: ChatSummary[], cardId: string): ChatSummary[] {
  return chats.filter((chat) => chat.cardId === cardId);
}

export function boundUsageCards(usage: WorldbookUsageCard[]): WorldbookUsageCard[] {
  return usage.filter((card) => card.primary || card.additional);
}

/** 世界书列表摘要，对齐 Kotlin BookList 的“名字 + 条目数”。 */
export function summarizeWorldbook(name: string, entries: number): string {
  return `${name} · ${entries} 条`;
}

/** 编辑一本世界书只替换该名字的草稿，其他书保持不变。 */
export function replaceBookEntries(
  books: Record<string, WorldEntry[]>,
  name: string,
  entries: WorldEntry[],
): Record<string, WorldEntry[]> {
  return { ...books, [name]: entries };
}

export function addWorldEntry(entries: WorldEntry[], entry: WorldEntry): WorldEntry[] {
  return [...entries, entry];
}

export function updateWorldEntry(entries: WorldEntry[], index: number, patch: Partial<WorldEntry>): WorldEntry[] {
  return entries.map((entry, current) => current === index ? { ...entry, ...patch } : entry);
}

export function deleteWorldEntry(entries: WorldEntry[], index: number): WorldEntry[] {
  return entries.filter((_, current) => current !== index);
}

export function nextEntryId(entries: WorldEntry[]): number {
  return Math.max(-1, ...entries.map((entry) => entry.id ?? -1)) + 1;
}

export function emptyWorldEntry(id: number | null = null, comment = ''): WorldEntry {
  return {
    id, comment, keys: [], secondaryKeys: [], content: '', enabled: true,
    constant: false, selective: false, insertionOrder: 100, position: 'before_char',
    raw: { extensions: { depth: 4, role: 0 } },
  };
}

export function splitKeys(text: string): string[] {
  return text.split(/[,，]/).map((item) => item.trim()).filter(Boolean);
}

export type WorldEntryFilter = 'all' | 'constant' | 'keyword' | 'disabled';

export function filterWorldEntries(
  entries: WorldEntry[],
  query: string,
  filter: WorldEntryFilter,
): Array<{ entry: WorldEntry; index: number }> {
  const q = query.trim().toLowerCase();
  const out: Array<{ entry: WorldEntry; index: number }> = [];
  for (let index = 0; index < entries.length; index++) {
    const entry = entries[index];
    if (filter === 'constant' && (!entry.enabled || !entry.constant)) continue;
    if (filter === 'keyword' && (!entry.enabled || entry.constant)) continue;
    if (filter === 'disabled' && entry.enabled) continue;
    if (q) {
      const hit =
        entry.comment.toLowerCase().includes(q) ||
        entry.content.toLowerCase().includes(q) ||
        entry.keys.some((k) => k.toLowerCase().includes(q)) ||
        entry.secondaryKeys.some((k) => k.toLowerCase().includes(q));
      if (!hit) continue;
    }
    out.push({ entry, index });
  }
  return out;
}

export function duplicateWorldEntry(entries: WorldEntry[], index: number): { entries: WorldEntry[]; nextIndex: number } {
  const src = entries[index];
  if (!src) return { entries, nextIndex: index };
  const copy: WorldEntry = {
    ...src,
    id: nextEntryId(entries),
    comment: src.comment ? `${src.comment}（副本）` : `条目 ${entries.length + 1}`,
    keys: [...src.keys],
    secondaryKeys: [...src.secondaryKeys],
    raw: src.raw ? JSON.parse(JSON.stringify(src.raw)) as Record<string, unknown> : {},
  };
  const next = [...entries.slice(0, index + 1), copy, ...entries.slice(index + 1)];
  return { entries: next, nextIndex: index + 1 };
}

function toStringList(v: unknown): string[] {
  if (Array.isArray(v)) return v.map((x) => String(x ?? '').trim()).filter(Boolean);
  if (typeof v === 'string') return splitKeys(v);
  return [];
}

function normalizeImportedEntry(raw: Record<string, unknown>, idx: number): WorldEntry {
  const ext = (raw.extensions && typeof raw.extensions === 'object' ? raw.extensions : {}) as Record<string, unknown>;
  const disabled = raw.disable === true || raw.enabled === false;
  const rawPos = raw.position;
  let position = 'before_char';
  if (rawPos === 'after_char' || rawPos === 1) position = 'after_char';
  else if (rawPos === 'depth' || rawPos === 4 || ext.position === 4) position = 'depth';
  const depth = Number(raw.depth ?? ext.depth ?? 4);
  const role = Number(raw.role ?? ext.role ?? 0);
  return {
    id: typeof raw.uid === 'number' ? raw.uid : (typeof raw.id === 'number' ? raw.id : idx),
    comment: String(raw.comment ?? raw.name ?? '').trim(),
    keys: toStringList(raw.key ?? raw.keys),
    secondaryKeys: toStringList(raw.keysecondary ?? raw.secondary_keys ?? raw.secondaryKeys),
    content: String(raw.content ?? ''),
    enabled: !disabled,
    constant: Boolean(raw.constant),
    selective: Boolean(raw.selective),
    insertionOrder: Number(raw.order ?? raw.insertion_order ?? raw.insertionOrder ?? 100) || 100,
    position,
    raw: {
      ...raw,
      extensions: {
        ...ext,
        depth: Number.isFinite(depth) ? depth : 4,
        role: Number.isFinite(role) ? role : 0,
        ...(position === 'depth' ? { position: 4 } : {}),
      },
    },
  };
}

/** 解析 SillyTavern / Parink 世界书 JSON（支持数组、{ entries: [] }、{ entries: { "0": {} } }）。 */
export function parseImportedWorldbookJson(
  rawText: string,
  fallbackName: string,
): { name: string; entries: WorldEntry[] } {
  const parsed: unknown = JSON.parse(rawText);
  let name = fallbackName.replace(/\.json$/i, '').trim() || '导入世界书';
  let list: unknown[] = [];
  if (Array.isArray(parsed)) {
    list = parsed;
  } else if (parsed && typeof parsed === 'object') {
    const obj = parsed as Record<string, unknown>;
    if (typeof obj.name === 'string' && obj.name.trim()) name = obj.name.trim();
    const entries = obj.entries;
    if (Array.isArray(entries)) list = entries;
    else if (entries && typeof entries === 'object') list = Object.values(entries as Record<string, unknown>);
  }
  const normalized = list
    .filter((item): item is Record<string, unknown> => Boolean(item && typeof item === 'object'))
    .map((item, idx) => normalizeImportedEntry(item, idx));
  return { name, entries: normalized };
}

export function exportWorldbookJson(name: string, entries: WorldEntry[]): string {
  const map: Record<string, Record<string, unknown>> = {};
  entries.forEach((entry, idx) => {
    const uid = entry.id ?? idx;
    const ext = (entry.raw?.extensions && typeof entry.raw.extensions === 'object'
      ? entry.raw.extensions
      : {}) as Record<string, unknown>;
    map[String(idx)] = {
      uid,
      key: entry.keys,
      keysecondary: entry.secondaryKeys,
      comment: entry.comment,
      content: entry.content,
      constant: entry.constant,
      selective: entry.selective,
      order: entry.insertionOrder,
      position: entry.position === 'after_char' ? 1 : entry.position === 'depth' ? 4 : 0,
      disable: !entry.enabled,
      depth: Number(ext.depth ?? 4),
      role: Number(ext.role ?? 0),
      extensions: ext,
    };
  });
  return JSON.stringify({ name, entries: map }, null, 2);
}
