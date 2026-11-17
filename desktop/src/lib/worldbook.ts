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
