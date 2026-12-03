import { expect, it } from 'vitest';
import { previewInvoke } from './previewMock';
import type { BackupPreview, ExportReport, WorldbookBinding, WorldbookUsage } from '../types';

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
