import { expect, it } from 'vitest';
import { previewInvoke } from './previewMock';
import type { BackupPreview, ChatSummary, ExportReport, Message, WorldbookBinding, WorldbookUsage } from '../types';

it('creates a chat with its opening floor instead of returning null', async () => {
  const before = await previewInvoke<ChatSummary[]>('list_chats', { cardId: 'demo-card-1' });
  const created = await previewInvoke<ChatSummary | null>('create_chat', { cardId: 'demo-card-1' });
  try {
    // 回归：曾经的 previewInvoke 对未实现命令静默返回 null，调用方 openChat(created) 直接抛 reading 'id'。
    expect(created).not.toBeNull();
    expect(created?.cardId).toBe('demo-card-1');
    expect(created?.title.length).toBeGreaterThan(0);
    expect(created?.floors).toBe(1);

    const chats = await previewInvoke<ChatSummary[]>('list_chats', { cardId: 'demo-card-1' });
    expect(chats.length).toBe(before.length + 1);

    const messages = await previewInvoke<Message[]>('list_messages', { chatId: created?.id });
    expect(messages).toHaveLength(1);
    expect(messages[0].seq).toBe(0);
    expect(messages[0].role).toBe('opening');
    expect(messages[0].content.length).toBeGreaterThan(0);
  } finally {
    if (created) await previewInvoke('delete_chat', { id: created.id });
  }
});

it('keeps list_chats scoped to the requested card', async () => {
  const scoped = await previewInvoke<ChatSummary[]>('list_chats', { cardId: 'demo-card-2' });
  expect(scoped).toEqual([]);
  const first = await previewInvoke<ChatSummary[]>('list_chats', { cardId: 'demo-card-1' });
  expect(first.length).toBeGreaterThan(0);
  expect(first.every((chat) => chat.cardId === 'demo-card-1')).toBe(true);
});

it('forks a chat up to the requested floor without touching the source', async () => {
  const source = await previewInvoke<ChatSummary[]>('list_chats', { cardId: 'demo-card-1' });
  const origin = source[0];
  const forked = await previewInvoke<ChatSummary>('fork_chat', { chatId: origin.id, throughSeq: 1 });
  try {
    expect(forked.id).not.toBe(origin.id);
    expect(forked.cardId).toBe(origin.cardId);
    expect(forked.floors).toBe(2);
    const copied = await previewInvoke<Message[]>('list_messages', { chatId: forked.id });
    expect(copied.map((m) => m.seq)).toEqual([0, 1]);
    const original = await previewInvoke<Message[]>('list_messages', { chatId: origin.id });
    expect(original.length).toBeGreaterThan(copied.length);
  } finally {
    await previewInvoke('delete_chat', { id: forked.id });
  }
});

it('shows the worldbook primary card and reflects changes to additional bindings', async () => {
  const name = '阿卡姆 · 1925 设定集';
  const primary = 'demo-card-1';
  const additional = 'demo-card-2';
  const original = await previewInvoke<WorldbookBinding>('get_worldbook_binding', { cardId: additional });
  const usage = () => previewInvoke<WorldbookUsage>('worldbook_usage', { name });
  try {
    expect((await usage()).cards.find((card) => card.cardId === primary)).toMatchObject({
      primary: true,
      chats: expect.arrayContaining([expect.objectContaining({ id: 'demo-chat-1' })]),
    });
    await previewInvoke('set_worldbook_binding', { cardId: additional, binding: { primary: null, additional: [name] } });
    expect((await usage()).cards.find((card) => card.cardId === additional)).toMatchObject({ primary: false, additional: true });
  } finally {
    await previewInvoke('set_worldbook_binding', { cardId: additional, binding: original });
  }
});

it('returns a structured BackupPreview for inspect_backup in preview mode', async () => {
  const preview = await previewInvoke<BackupPreview>('inspect_backup', { path: 'demo.zip' });
  expect(preview).toMatchObject({
    selection: null,
    replacedChats: 0,
  });
  expect(preview.cards).toBeGreaterThan(0);
  expect(preview.chats).toBeGreaterThan(0);
  expect(preview.messages).toBeGreaterThan(0);
});

it('returns structured mock results for export_selected_bundle, export_novel, and export_backup', async () => {
  const report = await previewInvoke<ExportReport>('export_selected_bundle', {
    path: 'preview/export.zip',
    selection: { settings: true, texts: true, illustrations: false, api: false, cards: true },
  });
  expect(report).not.toBeNull();
  expect(report.settings.selected).toBe(true);
  expect(report.illustrations.selected).toBe(false);
  expect(report.illustrations.entries).toBe(0);
  expect(report.entries).toBe(report.settings.entries + report.texts.entries + report.cards.entries);
  expect(report.bytes).toBeGreaterThan(0);

  const chapters = await previewInvoke<number>('export_novel', { chatId: 'demo-chat-1', path: 'preview/demo.epub' });
  expect(typeof chapters).toBe('number');
  expect(chapters).toBeGreaterThan(0);

  const backupBytes = await previewInvoke<number>('export_backup', { path: 'preview/backup.zip' });
  expect(typeof backupBytes).toBe('number');
  expect(backupBytes).toBeGreaterThan(0);
});
