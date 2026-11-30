import { expect, it } from 'vitest';
import { previewInvoke } from './previewMock';
import type { BackupPreview, WorldbookBinding, WorldbookUsage } from '../types';

it('shows the worldbook primary card and reflects changes to additional bindings', async () => {
  const name = '旧城雨夜设定集';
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
