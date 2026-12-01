import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { describe, expect, it, vi } from 'vitest';

const apiMocks = vi.hoisted(() => ({
  renderFloors: vi.fn(async () => ({})),
  webSearchConfig: vi.fn(async () => ({ enabled: false })),
  deleteChat: vi.fn(async () => undefined),
  renameChat: vi.fn(async () => undefined),
}));

vi.mock('../lib/api', () => ({
  api: apiMocks,
}));

import { ConfirmProvider } from './ConfirmDialog';
import { Sidebar } from './Sidebar';
import { ChatView } from './ChatView';
import type { CardSummary, CharacterCard, ChatSummary, Message, ModelProfile } from '../types';
import { installMiniDom } from '../test/setupDom';


const flush = async () => {
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();
  });
};

const cardSummary: CardSummary = {
  id: 'card-1', name: '艾拉', creator: '作者', tags: [], hasCover: false,
  sourceSha256: 'a', cardSha256: 'b', importedAt: 1, updatedAt: 1,
};
const card: CharacterCard = {
  name: '艾拉', spec: 'chara_card_v2', description: 'desc', personality: '',
  scenario: '', firstMes: '欢迎', mesExample: '', systemPrompt: '', postHistoryInstructions: '',
  creatorNotes: '', creator: '作者', characterVersion: '1', tags: [], alternateGreetings: [],
  book: null, extensions: {}, raw: {},
};
const chat: ChatSummary = {
  id: 'chat-1', cardId: 'card-1', title: '酒馆', openingId: 'primary',
  createdAt: 1, updatedAt: 1, preview: '', floors: 4,
};
const profile: ModelProfile = {
  id: 'prof-1', name: '主力', kind: 'responses', endpoint: 'https://api.openai.com/v1',
  model: 'gpt-5', temperature: 0.8, maxTokens: 2048, updatedAt: 1,
  serviceId: 'svc-1', serviceName: 'OpenAI', reasoning: 'medium', contextSize: 32000,
};

describe('Wave 1 parity UI surfaces', () => {
  it('Sidebar exposes JSONL import button only when a card is selected and triggers handler', async () => {
    const { body } = installMiniDom();
    const container = body.ownerDocument.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onImportChat = vi.fn(async () => undefined);

    act(() => {
      root.render(
        <ConfirmProvider>
          <Sidebar
            cards={[cardSummary]}
            covers={{}}
            chats={[chat]}
            selectedCardId="card-1"
            currentChatId="chat-1"
            onSelectCard={() => undefined}
            onSelectChat={() => undefined}
            onImport={async () => undefined}
            onImportChat={onImportChat}
            onNewChat={() => undefined}
            onDeleteCard={() => undefined}
            onEditCard={() => undefined}
            onOpenSettings={() => undefined}
            onOpenWorkbench={() => undefined}
            onOpenWorldbook={() => undefined}
            onCurrentChatDeleted={() => undefined}
          />
        </ConfirmProvider>,
      );
    });

    // 四分区侧栏：JSONL 导入属于「对话」分区的卡片级操作。
    act(() => { (container.querySelector('[data-testid="parink-sidebar-nav-chats"]') as HTMLElement).click(); });

    const btn = container
      .querySelectorAll('button')
      .find((b: any) => b.getAttribute('aria-label') === '导入 JSONL 对话');
    expect(btn).toBeTruthy();
    act(() => { btn.click(); });
    await flush();
    expect(onImportChat).toHaveBeenCalledTimes(1);

    act(() => { root.unmount(); });
  });

  it('ChatView renders 保存并重算状态 only for last assistant floor and dispatches correct callback', async () => {
    const { body } = installMiniDom();
    const container = body.ownerDocument.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onEditMessage = vi.fn(async () => undefined);
    const onEditMessageAndRecompute = vi.fn(async () => undefined);
    const messages: Message[] = [
      { id: 101, chatId: 'chat-1', seq: 0, role: 'opening', content: '开场。', createdAt: 1, variables: null, swipes: null, swipeId: 0 },
      { id: 102, chatId: 'chat-1', seq: 1, role: 'assistant', content: '上一轮回复。', createdAt: 2, variables: null, swipes: null, swipeId: 0 },
      { id: 103, chatId: 'chat-1', seq: 2, role: 'user', content: '玩家发言。', createdAt: 3, variables: null, swipes: null, swipeId: 0 },
      { id: 104, chatId: 'chat-1', seq: 3, role: 'assistant', content: '最后一楼。', createdAt: 4, variables: null, swipes: null, swipeId: 0 },
    ];

    act(() => {
      root.render(
        <ConfirmProvider>
          <ChatView
            chat={chat}
            card={card}
            messages={messages}
            profiles={[profile]}
            profileId="prof-1"
            onProfileChange={() => undefined}
            generation={null}
            busy={false}
            regeneratingId={null}
            onSend={async () => undefined}
            onStop={async () => undefined}
            onRegenerate={async () => undefined}
            onSwipe={async () => undefined}
            onLoadOlder={async () => undefined}
            onFork={async () => undefined}
            onExport={async () => undefined}
            onExportNovel={async () => undefined}
            settingsOpen={false}
            onSearch={async () => []}
            onOpenWorkbench={() => undefined}
            onOpenStory={() => undefined}
            onOpenDice={() => undefined}
            onReview={() => undefined}
            onEditMessage={onEditMessage}
            onEditMessageAndRecompute={onEditMessageAndRecompute}
            onDeleteAfter={async () => undefined}
            onForkFrom={async () => undefined}
            memoryOptions={[]}
            illustrations={[]}
            onIllustrate={async () => undefined}
            onDeleteIllustration={async () => undefined}
            onSelectIllustration={async () => undefined}
            pluginDraft={null}
            onPluginDraftConsumed={() => undefined}
            reading={{ fontSize: 16, lineHeight: 1.75 }}
            onReadingChange={() => undefined}
            immersed={false}
            onToggleImmersed={() => undefined}
            galleryOpen={false}
            onGalleryClose={() => undefined}
            searchOpen={false}
            onSearchClose={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();

    const openEditorFor = (msgId: number) => {
      const article = container.querySelector(`#message-${msgId}`);
      act(() => { article.querySelector('[aria-label="更多操作"]').click(); });
      const editBtn = article.querySelectorAll('.actions-menu-item').find((item: any) => item.textContent.includes('编辑'));
      act(() => { editBtn.click(); });
    };

    // 非最后一楼 AI 消息：不出现「保存并重算状态」
    openEditorFor(102);
    let buttons = container.querySelectorAll('.message-editor-actions button').map((b: any) => b.textContent);
    expect(buttons).toContain('保存');
    expect(buttons).not.toContain('保存并重算状态');

    // 最后一楼（AI）：同时出现「保存」与「保存并重算状态」
    openEditorFor(104);
    const actionBtns = container.querySelectorAll('.message-editor-actions button');
    buttons = actionBtns.map((b: any) => b.textContent);
    expect(buttons).toContain('保存');
    expect(buttons).toContain('保存并重算状态');

    const recomputeBtn = actionBtns.find((b: any) => b.textContent === '保存并重算状态');
    act(() => { recomputeBtn.click(); });
    await flush();
    expect(onEditMessageAndRecompute).toHaveBeenCalledWith(104, '最后一楼。');
    expect(onEditMessage).not.toHaveBeenCalled();

    // 重新打开后点击普通「保存」走 onEditMessage
    openEditorFor(104);
    const saveBtn = container.querySelectorAll('.message-editor-actions button').find((b: any) => b.textContent.includes('保存') && !b.textContent.includes('重算'));
    act(() => { saveBtn.click(); });
    await flush();
    expect(onEditMessage).toHaveBeenCalledWith(104, '最后一楼。');

    act(() => { root.unmount(); });
  });
});
