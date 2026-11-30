import { useCallback, useState } from 'react';

const key = (chatId: string) => `parink:chat-draft:${chatId}`;
const fallback = new Map<string, string>();

export function readChatDraft(chatId: string): string {
  if (fallback.has(chatId)) return fallback.get(chatId)!;
  try { return localStorage.getItem(key(chatId)) ?? ''; }
  catch { return ''; }
}

export function writeChatDraft(chatId: string, text: string): void {
  try {
    if (text) localStorage.setItem(key(chatId), text);
    else localStorage.removeItem(key(chatId));
    fallback.delete(chatId);
  } catch {
    if (text) fallback.set(chatId, text);
    else fallback.delete(chatId);
  }
}

export function clearChatDraft(chatId: string): void {
  writeChatDraft(chatId, '');
  writeChatDraft(`dice:${chatId}`, '');
}

export function useChatDraft(chatId?: string) {
  const [, refresh] = useState(0);
  const setDraft = useCallback((text: string) => {
    if (!chatId) return;
    writeChatDraft(chatId, text);
    refresh((revision) => revision + 1);
  }, [chatId]);
  return [chatId ? readChatDraft(chatId) : '', setDraft] as const;
}
