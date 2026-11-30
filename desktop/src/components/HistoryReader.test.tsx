import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const apiMocks = vi.hoisted(() => ({
  listMessages: vi.fn(),
  listMessagesFrom: vi.fn(),
  renderFloors: vi.fn(),
}));

vi.mock('../lib/api', () => ({ api: apiMocks }));
vi.mock('./MessageContent', () => ({
  MessageContent: ({ content }: { content: string }) => <div className="mock-content">{content}</div>,
}));

import { HistoryReader } from './HistoryReader';
import { __resetBackStackForTest } from '../lib/backStack';
import type { CharacterCard, Message } from '../types';
import { installMiniDom } from '../test/setupDom';


const flush = async () => {
  for (let i = 0; i < 6; i++) {
    await act(async () => { await Promise.resolve(); });
  }
};

const card: CharacterCard = {
  raw: {},
  spec: 'chara_card_v2',
  name: '林雾',
  description: '',
  personality: '',
  scenario: '',
  firstMes: '',
  mesExample: '',
  alternateGreetings: [],
  tags: [],
  creator: '',
  characterVersion: '1.0',
  creatorNotes: '',
  systemPrompt: '',
  postHistoryInstructions: '',
  extensions: {},
  book: null,
};

const makeMsg = (seq: number): Message => ({
  id: 100 + seq,
  chatId: 'chat-1',
  seq,
  role: seq % 2 === 0 ? 'assistant' : 'user',
  content: `楼层 ${seq}`,
  createdAt: 1700000000000 + seq * 1000,
  variables: null,
  swipes: null,
  swipeId: 0,
});

describe('HistoryReader', () => {
  beforeEach(() => {
    __resetBackStackForTest();
    apiMocks.listMessages.mockReset();
    apiMocks.listMessagesFrom.mockReset();
    apiMocks.renderFloors.mockReset();
    apiMocks.renderFloors.mockResolvedValue({});
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('does not dead-end when clicking prev hits an empty seq gap (missing seq 0)', async () => {
    const { doc } = installMiniDom();
    const container = doc.createElement('div');
    doc.body.appendChild(container);
    const root = createRoot(container);

    // Target is seq 11; 10 messages before (seqs 1..10, seq 0 deleted) so hasPrev starts true.
    const beforeTen = Array.from({ length: 10 }, (_, i) => makeMsg(i + 1));
    const fromTarget = [makeMsg(11), makeMsg(12)];
    apiMocks.listMessages
      .mockResolvedValueOnce(beforeTen) // initial target load (before 11, limit 10)
      .mockResolvedValueOnce([]); // clicking prev (before 1, limit 30) returns empty
    apiMocks.listMessagesFrom.mockResolvedValueOnce(fromTarget);

    act(() => {
      root.render(
        <HistoryReader
          target={makeMsg(11)}
          card={card}
          latestSeq={50}
          illustrationsByMsg={new Map()}
          onClose={() => undefined}
        />,
      );
    });
    await flush();

    const prevBtn = container.querySelector('[aria-label="上一页楼层"]');
    const nextBtn = container.querySelector('[aria-label="下一页楼层"]');
    expect(prevBtn.disabled).toBe(false);
    expect(nextBtn.disabled).toBe(false);
    expect(container.textContent).toContain('历史楼层 #1–#12');

    // Click Prev -> backend returns [] -> should disable Prev, keep current page & Next enabled (no error state)
    act(() => { prevBtn.click(); });
    await flush();

    expect(apiMocks.listMessages).toHaveBeenCalledTimes(2);
    expect(container.textContent).toContain('历史楼层 #1–#12');
    expect(container.textContent).not.toContain('无法读取这一页楼层');
    expect(prevBtn.disabled).toBe(true);
    expect(nextBtn.disabled).toBe(false);

    act(() => { root.unmount(); });
  });

  it('closes on window Escape regardless of focus and blocks propagation to App bubble listener', async () => {
    const { doc, win } = installMiniDom();
    const container = doc.createElement('div');
    doc.body.appendChild(container);
    const root = createRoot(container);

    apiMocks.listMessages.mockResolvedValueOnce([]);
    apiMocks.listMessagesFrom.mockResolvedValueOnce([makeMsg(0)]);

    const onClose = vi.fn();
    const appBubbleHandler = vi.fn();
    win.addEventListener('keydown', appBubbleHandler);

    act(() => {
      root.render(
        <HistoryReader
          target={makeMsg(0)}
          card={card}
          latestSeq={5}
          illustrationsByMsg={new Map()}
          onClose={onClose}
        />,
      );
    });
    await flush();

    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(appBubbleHandler).not.toHaveBeenCalled();

    win.removeEventListener('keydown', appBubbleHandler);
    act(() => { root.unmount(); });
  });
});
