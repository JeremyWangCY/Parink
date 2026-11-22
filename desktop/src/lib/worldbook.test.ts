import { describe, expect, it } from 'vitest';
import {
  addWorldEntry, bindingJson, bindingRole, boundUsageCards, chatsForCard, deleteWorldEntry,
  duplicateWorldEntry, emptyBinding, emptyWorldEntry, exportWorldbookJson, filterWorldEntries,
  isBookBound, nextEntryId, parseBinding, parseImportedWorldbookJson, primaryName,
  replaceBookEntries, serializeBinding, summarizeWorldbook, toggleAdditional, updateWorldEntry,
} from './worldbook';
import type { ChatSummary, WorldEntry, WorldbookBinding, WorldbookUsageCard } from '../types';

const card = { name: '白塔', book: { name: '白塔之书', entries: [], scanDepth: 2, tokenBudget: 0, recursive: false } };
const cardNoBook = { name: '黑港', book: null };

function entry(name: string): WorldEntry {
  return { ...emptyWorldEntry(1, name), content: `${name} 的内容` };
}

function chat(id: string, cardId: string, title: string): ChatSummary {
  return { id, cardId, title, openingId: '', createdAt: 0, updatedAt: 0, preview: null, floors: 0 };
}

describe('世界书 Binding', () => {
  it('parses the Kotlin {primary, additional} shape and drops empty duplicates', () => {
    expect(parseBinding({ primary: ' 主书 ', additional: ['附书', ' 附书 ', '', 3, null] }))
      .toEqual({ primary: '主书', additional: ['附书'] });
    expect(parseBinding(null)).toEqual({ primary: null, additional: [] });
    expect(parseBinding({ additional: 'not-array' })).toEqual({ primary: null, additional: [] });
  });

  it('serializes deterministically without adding fields', () => {
    const binding = serializeBinding({ primary: '', additional: ['A', 'A', ''] });
    expect(binding).toEqual({ primary: null, additional: ['A'] });
    expect(JSON.parse(bindingJson(binding as WorldbookBinding))).toEqual({ primary: null, additional: ['A'] });
  });

  it('toggles only additional and keeps primary', () => {
    const before = { primary: '主书', additional: ['A'] };
    expect(toggleAdditional(before, 'B')).toEqual({ primary: '主书', additional: ['A', 'B'] });
    expect(toggleAdditional(toggleAdditional(before, 'B'), 'A')).toEqual({ primary: '主书', additional: ['B'] });
    expect(before).toEqual({ primary: '主书', additional: ['A'] });
  });

  it('resolves primary using Kotlin defaults and distinguishes primary/additional visibility', () => {
    expect(primaryName(emptyBinding(), card)).toBe('白塔之书');
    expect(primaryName(emptyBinding(), cardNoBook)).toBe('黑港');
    expect(primaryName({ primary: '覆盖书', additional: [] }, card)).toBe('覆盖书');
    expect(bindingRole({ primary: null, additional: ['附书'] }, card, '白塔之书')).toBe('primary');
    expect(bindingRole({ primary: null, additional: ['附书'] }, card, '附书')).toBe('additional');
    expect(bindingRole({ primary: null, additional: ['附书'] }, card, '无关')).toBeNull();
    expect(isBookBound({ primary: null, additional: ['附书'] }, cardNoBook, '附书')).toBe(true);
  });

  it('shows chats by cardId, not by inventing a chat-level binding', () => {
    const chats = [chat('c1', 'cardA', '第一话'), chat('c2', 'cardA', '第二话'), chat('c3', 'cardB', '别处')];
    expect(chatsForCard(chats, 'cardA').map((item) => item.id)).toEqual(['c1', 'c2']);
    const usage: WorldbookUsageCard[] = [
      { cardId: 'cardA', cardName: '白塔', primaryName: '白塔之书', primary: true, additional: false, chats: chatsForCard(chats, 'cardA') },
      { cardId: 'cardB', cardName: '黑港', primaryName: '黑港', primary: false, additional: false, chats: [] },
    ];
    expect(boundUsageCards(usage).map((item) => item.cardId)).toEqual(['cardA']);
  });
});

describe('世界书条目列表操作', () => {
  it('lists and updates entries in place without mutating the original list', () => {
    const entries = [entry('甲'), { ...entry('乙'), id: 2 }];
    const updated = updateWorldEntry(entries, 1, { content: '改过' });
    expect(updated[1].content).toBe('改过');
    expect(entries[1].content).toBe('乙 的内容');
    expect(updated[1].comment).toBe('乙');
  });

  it('adds and deletes entries with stable next ids', () => {
    const entries = [entry('甲'), { ...entry('乙'), id: 2 }];
    expect(nextEntryId(entries)).toBe(3);
    const added = addWorldEntry(entries, emptyWorldEntry(nextEntryId(entries), '丙'));
    expect(added.map((item) => item.comment)).toEqual(['甲', '乙', '丙']);
    const removed = deleteWorldEntry(added, 0);
    expect(removed.map((item) => item.comment)).toEqual(['乙', '丙']);
    expect(entries).toHaveLength(2);
  });

  it('editing book A leaves book B untouched', () => {
    const books = { A: [entry('A1')], B: [entry('B1')] };
    const next = replaceBookEntries(books, 'A', [entry('A2')]);
    expect(next.A[0].comment).toBe('A2');
    expect(next.B).toEqual(books.B);
    expect(books.A[0].comment).toBe('A1');
    expect(summarizeWorldbook('A', next.A.length)).toBe('A · 1 条');
  });

  it('filters entries by query and status, duplicates entries, and round-trips SillyTavern JSON', () => {
    const entries = [
      { ...entry('常驻设定'), id: 1, constant: true, enabled: true, keys: [] },
      { ...entry('青行灯'), id: 2, constant: false, enabled: true, keys: ['青行灯', '怪谈'] },
      { ...entry('草稿条目'), id: 3, constant: false, enabled: false, keys: ['测试'] },
    ];
    expect(filterWorldEntries(entries, '', 'constant').map((r) => r.index)).toEqual([0]);
    expect(filterWorldEntries(entries, '', 'keyword').map((r) => r.index)).toEqual([1]);
    expect(filterWorldEntries(entries, '', 'disabled').map((r) => r.index)).toEqual([2]);
    expect(filterWorldEntries(entries, '怪谈', 'all').map((r) => r.index)).toEqual([1]);

    const dup = duplicateWorldEntry(entries, 1);
    expect(dup.entries).toHaveLength(4);
    expect(dup.nextIndex).toBe(2);
    expect(dup.entries[2].comment).toBe('青行灯（副本）');
    expect(dup.entries[2].id).toBe(4);

    const exported = exportWorldbookJson('怪谈书', dup.entries);
    const imported = parseImportedWorldbookJson(exported, 'fallback.json');
    expect(imported.name).toBe('怪谈书');
    expect(imported.entries).toHaveLength(4);
    expect(imported.entries[1].keys).toEqual(['青行灯', '怪谈']);
    expect(imported.entries[3].enabled).toBe(false);
  });
});
