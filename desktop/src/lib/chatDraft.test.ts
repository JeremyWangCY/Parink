import { afterEach, describe, expect, it, vi } from 'vitest';
import { clearChatDraft, readChatDraft, writeChatDraft } from './chatDraft';

describe('chatDraft', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('persists, reads, and clears chat and dice drafts in localStorage', () => {
    const store = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => store.get(k) ?? null,
      setItem: (k: string, v: string) => { store.set(k, v); },
      removeItem: (k: string) => { store.delete(k); },
    });

    writeChatDraft('chat-a', '你好');
    writeChatDraft('dice:chat-a', '1d100=42');
    expect(readChatDraft('chat-a')).toBe('你好');
    expect(readChatDraft('dice:chat-a')).toBe('1d100=42');

    clearChatDraft('chat-a');
    expect(readChatDraft('chat-a')).toBe('');
    expect(readChatDraft('dice:chat-a')).toBe('');
    expect(store.size).toBe(0);
  });

  it('falls back to in-memory map when localStorage throws and deletes empty entries', () => {
    vi.stubGlobal('localStorage', {
      getItem: () => { throw new Error('denied'); },
      setItem: () => { throw new Error('quota'); },
      removeItem: () => { throw new Error('denied'); },
    });

    writeChatDraft('chat-b', '暂存草稿');
    expect(readChatDraft('chat-b')).toBe('暂存草稿');

    writeChatDraft('chat-b', '');
    expect(readChatDraft('chat-b')).toBe('');

    // Once storage recovers, cleared fallback entry should not shadow storage.
    const recovered = new Map<string, string>([['parink:chat-draft:chat-b', '已恢复']]);
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => recovered.get(k) ?? null,
      setItem: (k: string, v: string) => { recovered.set(k, v); },
      removeItem: (k: string) => { recovered.delete(k); },
    });
    expect(readChatDraft('chat-b')).toBe('已恢复');
    clearChatDraft('chat-b');
    expect(readChatDraft('chat-b')).toBe('');
  });
});
