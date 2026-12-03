import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const apiMocks = vi.hoisted(() => ({
  renderFloors: vi.fn(async () => ({})),
  webSearchConfig: vi.fn(async () => ({ enabled: false })),
  runDebugger: vi.fn(),
  applyDebuggerRegex: vi.fn(async () => undefined),
  distillWritingSkill: vi.fn(),
  listWritingSkills: vi.fn(async () => ({ catalog: [], enabled: [] })),
  saveWritingSkills: vi.fn(async () => undefined),
  settingsBundle: vi.fn(async () => ({})),
  listPresets: vi.fn(async () => []),
  listSheets: vi.fn(async () => []),
  listStyles: vi.fn(async () => []),
  listPlugins: vi.fn(async () => []),
  listImageStyles: vi.fn(async () => []),
  profileKeyPresent: vi.fn(async () => true),
  mediaKeyPresent: vi.fn(async () => false),
  listProfiles: vi.fn(async () => []),
  usageStats: vi.fn(async () => ({ totals: { calls: 0, inputTokens: 0, cachedTokens: 0, outputTokens: 0, millis: 0, toolCalls: 0 }, byStage: [], byModel: [], rounds: [] })),
  listGallery: vi.fn(async () => []),
  listAllIllustrations: vi.fn(async () => []),
  dataDirectory: vi.fn(async () => 'C:/parink'),
}));

vi.mock('../lib/api', () => ({
  api: apiMocks,
}));

vi.mock('@tauri-apps/api/app', () => ({
  getVersion: vi.fn(async () => '0.2.0'),
}));

vi.mock('@tauri-apps/plugin-dialog', () => ({
  open: vi.fn(async () => null),
  save: vi.fn(async () => null),
}));

import { ConfirmProvider } from './ConfirmDialog';
import { ChatView } from './ChatView';
import { DebugDialog } from './DebugDialog';
import { SettingsCenter } from './SettingsCenter';
import type { CharacterCard, ChatSummary, Message, ModelProfile } from '../types';
import { installMiniDom } from '../test/setupDom';


function setControlValue(el: any, nextValue: string) {
  const protoDesc = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el), 'value');
  act(() => {
    el.dispatchEvent({ type: 'focusin', bubbles: true, target: el });
    if (protoDesc?.set) protoDesc.set.call(el, nextValue);
    else el.value = nextValue;
    el.dispatchEvent({ type: 'input', bubbles: true, target: el });
    el.dispatchEvent({ type: 'keyup', bubbles: true, target: el });
    el.dispatchEvent({ type: 'change', bubbles: true, target: el });
    el.dispatchEvent({ type: 'focusout', bubbles: true, target: el });
  });
}

const flush = async () => {
  for (let i = 0; i < 4; i++) {
    await act(async () => { await Promise.resolve(); });
  }
};

const card: CharacterCard = {
  name: '艾拉', spec: 'chara_card_v2', description: '', personality: '',
  scenario: '', firstMes: '欢迎', mesExample: '', systemPrompt: '', postHistoryInstructions: '',
  creatorNotes: '', creator: '作者', characterVersion: '1', tags: [], alternateGreetings: [],
  book: null, extensions: {}, raw: {},
};
const chat: ChatSummary = {
  id: 'chat-1', cardId: 'card-1', title: '夜雨', openingId: 'primary',
  createdAt: 1, updatedAt: 1, preview: '', floors: 2,
};
const profile: ModelProfile = {
  id: 'prof-1', name: '主力', kind: 'openai', endpoint: 'https://api.openai.com/v1',
  model: 'gpt-4o-mini', temperature: 0.8, maxTokens: 2048, updatedAt: 1,
  serviceId: 'svc-1', serviceName: 'OpenAI', reasoning: null, contextSize: 0,
};

describe('Wave 2 parity UI surfaces', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('ChatView opens 调试 callback from assistant actions menu', async () => {
    const { body } = installMiniDom();
    const container = body.ownerDocument.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onDebug = vi.fn();
    const messages: Message[] = [
      { id: 101, chatId: 'chat-1', seq: 0, role: 'opening', content: '开场。', createdAt: 1, variables: null, swipes: null, swipeId: 0 },
      { id: 102, chatId: 'chat-1', seq: 1, role: 'assistant', content: '回复。', createdAt: 2, variables: null, swipes: null, swipeId: 0 },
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
            onDebug={onDebug}
            onEditMessage={async () => undefined}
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

    const msg = container.querySelector('#message-102');
    act(() => { msg.querySelector('[aria-label="更多操作"]').click(); });
    const debugBtn = msg.querySelectorAll('.actions-menu-item').find((b: any) => b.textContent.includes('调试'));
    expect(debugBtn).toBeTruthy();
    act(() => { debugBtn.click(); });
    expect(onDebug).toHaveBeenCalledWith(102);

    act(() => { root.unmount(); });
  });

  it('DebugDialog runs diagnostic, displays report, and applies regex decisions', async () => {
    const { body } = installMiniDom();
    const container = body.ownerDocument.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onApplied = vi.fn(async () => undefined);
    const notify = vi.fn();

    const regexDecisions = [{ index: 0, action: 'edit', findRegex: '/<status>(.*)/g', replaceString: '<span>$1</span>' }];
    apiMocks.runDebugger.mockResolvedValue({
      cause: 'card',
      diagnosis: '正则没有匹配 status 标签',
      fix: '更新第 0 条正则的 findRegex',
      regex: regexDecisions,
      calls: ['读第 2 楼', '看正则'],
    });

    act(() => {
      root.render(
        <DebugDialog
          open={true}
          chatId="chat-1"
          messageId={102}
          profileId="prof-1"
          onClose={() => undefined}
          onApplied={onApplied}
          notify={notify}
        />,
      );
    });
    await flush();

    const textarea = container.querySelector('textarea');
    setControlValue(textarea, '状态栏不显示');

    const startBtn = container.querySelectorAll('button').find((b: any) => b.textContent.includes('开始调试'));
    act(() => { startBtn.click(); });
    await flush();

    expect(apiMocks.runDebugger).toHaveBeenCalledWith('chat-1', 102, '状态栏不显示', 'prof-1');
    expect(container.textContent).toContain('卡的问题');
    expect(container.textContent).toContain('正则没有匹配 status 标签');

    const applyBtn = container.querySelectorAll('button').find((b: any) => b.textContent.includes('应用正则修改'));
    expect(applyBtn).toBeTruthy();
    act(() => { applyBtn.click(); });
    await flush();

    expect(apiMocks.applyDebuggerRegex).toHaveBeenCalledWith('chat-1', regexDecisions);
    expect(onApplied).toHaveBeenCalledTimes(1);
    expect(notify).toHaveBeenCalled();

    act(() => { root.unmount(); });
  });

  it('SettingsCenter WritingPanel supports distilling writing style from sample text', async () => {
    const { body } = installMiniDom();
    const container = body.ownerDocument.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    apiMocks.distillWritingSkill.mockResolvedValue({
      name: '冷雨白描',
      description: '夜晚孤独氛围适用',
      body: '- 短句拆行\n- 动作取代直白心理',
      builtin: false,
      stage: 'write',
    });

    act(() => {
      root.render(
        <ConfirmProvider>
          <SettingsCenter
            open={true}
            profiles={[profile]}
            chatId="chat-1"
            profileId="prof-1"
            onProfileChange={() => undefined}
            onClose={() => undefined}
            onSavedProfile={() => undefined}
            onProfilesChanged={() => undefined}
            notify={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();

    const writingTab = container.querySelectorAll('button').find((b: any) => b.textContent.includes('写作'));
    act(() => { writingTab.click(); });
    await flush();

    const distillToggle = container.querySelectorAll('button').find((b: any) => b.textContent === '样文提炼');
    expect(distillToggle).toBeTruthy();
    act(() => { distillToggle.click(); });

    const sampleArea = container
      .querySelectorAll('textarea')
      .find((t: any) => t.getAttribute('placeholder')?.includes('贴一段想学的文字'));
    setControlValue(sampleArea, '雨打在铁皮棚顶，他拧开打火机又合上。');

    const runDistillBtn = container.querySelectorAll('button').find((b: any) => b.textContent === '提炼文风');
    act(() => { runDistillBtn.click(); });
    await flush();

    expect(apiMocks.distillWritingSkill).toHaveBeenCalledWith(
      '雨打在铁皮棚顶，他拧开打火机又合上。',
      null,
      'write',
      'prof-1',
    );
    const nameInput = container
      .querySelectorAll('input')
      .find((i: any) => i.getAttribute('placeholder')?.includes('调查节奏'));
    expect(nameInput.value).toBe('冷雨白描');

    act(() => { root.unmount(); });
  });
});
