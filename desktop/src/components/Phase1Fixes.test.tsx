import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const hoisted = vi.hoisted(() => ({
  capturedPropsByMsg: new Map<number, Array<Record<string, unknown>>>(),
  apiMocks: {
    pluginResult: vi.fn(async () => undefined),
    pluginRequests: vi.fn<() => Promise<unknown[]>>(async () => []),
    listSheets: vi.fn(async () => []),
    getTableData: vi.fn(async () => ({})),
    previewPrompt: vi.fn(),
    usageStats: vi.fn(),
    listPluginContributions: vi.fn(async () => []),
    settingsBundle: vi.fn(async () => ({})),
    acuDiceState: vi.fn(async () => ({ suggestions: [] })),
    renderFloors: vi.fn(async () => ({})),
    illustrationData: vi.fn(async () => ''),
  },
  listenHandlers: new Map<string, (ev: { payload: unknown }) => void>(),
  directCoreInvoke: vi.fn(),
}));

vi.mock('../lib/api', () => ({
  api: hoisted.apiMocks,
}));

vi.mock('@tauri-apps/api/core', () => ({
  invoke: hoisted.directCoreInvoke,
}));

vi.mock('@tauri-apps/api/event', () => ({
  listen: vi.fn(async (event: string, cb: (ev: { payload: unknown }) => void) => {
    hoisted.listenHandlers.set(event, cb);
    return () => { hoisted.listenHandlers.delete(event); };
  }),
}));

vi.mock('@tauri-apps/api/window', () => ({
  getCurrentWindow: () => ({ minimize: vi.fn(), toggleMaximize: vi.fn(), close: vi.fn() }),
}));

vi.mock('./MessageContent', () => ({
  MessageContent: (props: Record<string, unknown> & { message: { id: number } }) => {
    const id = props.message.id;
    const list = hoisted.capturedPropsByMsg.get(id) ?? [];
    list.push({ ...props });
    hoisted.capturedPropsByMsg.set(id, list);
    return <div data-msg-id={id}>{String(props.content ?? '')}</div>;
  },
}));

import { ConfirmProvider } from './ConfirmDialog';
import { ChatView } from './ChatView';
import { Inspector } from './Inspector';
import { MobilePluginBridge } from './MobilePluginBridge';
import { TopBar } from './TopBar';
import type { CharacterCard, ChatSummary, Message, ModelProfile } from '../types';
import { installMiniDom } from '../test/setupDom';


const flush = async () => {
  for (let i = 0; i < 6; i++) {
    await act(async () => { await Promise.resolve(); });
  }
};

const card: CharacterCard = {
  raw: {},
  spec: 'chara_card_v3',
  name: '林雾',
  description: '',
  personality: '',
  scenario: '',
  firstMes: '你好',
  mesExample: '',
  systemPrompt: '',
  postHistoryInstructions: '',
  creatorNotes: '',
  creator: '',
  characterVersion: '',
  tags: [],
  alternateGreetings: [],
  book: null,
};

const chat: ChatSummary = {
  id: 'chat-1',
  cardId: 'card-1',
  title: '测试对话',
  openingId: 'primary',
  createdAt: 1,
  updatedAt: 1,
  preview: null,
  floors: 2,
};

describe('Phase 1 P0 前端修复回归', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    hoisted.capturedPropsByMsg.clear();
    hoisted.listenHandlers.clear();
  });

  afterEach(() => {
    delete (globalThis as any).window;
    delete (globalThis as any).document;
    delete (globalThis as any).fetch;
  });

  it('ChatView 流式更新且父回调重建时，传给已有楼层 MessageContent 的全部 props 引用保持稳定', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    const messages: Message[] = [
      { id: 1, chatId: 'chat-1', seq: 0, role: 'opening', content: '开场白', createdAt: 1, variables: null, swipes: null, swipeId: 0 },
      { id: 2, chatId: 'chat-1', seq: 1, role: 'user', content: '玩家提问', createdAt: 2, variables: null, swipes: null, swipeId: 0 },
    ];

    const renderWithStream = (text: string) => (
      <ConfirmProvider>
        <ChatView
          chat={chat}
          card={card}
          messages={messages}
          profiles={[]}
          profileId="prof-1"
          onProfileChange={() => undefined}
          generation={{ chatId: 'chat-1', generationId: 'g1', phase: 'running', text, error: null }}
          busy={true}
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
          onEditMessage={async () => undefined}
          onDeleteAfter={async () => undefined}
          onForkFrom={async () => undefined}
          memoryOptions={[]}
          illustrations={[]}
          onIllustrate={async () => undefined}
          onRedrawIllustration={async () => undefined}
          onRerollIllustration={async () => undefined}
          onDeleteIllustration={async () => undefined}
          onSelectIllustration={async () => undefined}
          pluginDraft={null}
          onPluginDraftConsumed={() => undefined}
          reading={{ fontSize: 16, lineHeight: 1.7 }}
          onReadingChange={() => undefined}
          immersed={false}
          onToggleImmersed={() => undefined}
          galleryOpen={false}
          onGalleryClose={() => undefined}
          searchOpen={false}
          onSearchClose={() => undefined}
          onFrameSend={() => undefined}
          onFrameInput={() => undefined}
          onFrameTrigger={() => undefined}
          onFrameSetMessage={() => undefined}
          onFrameMutated={() => undefined}
          notify={() => undefined}
        />
      </ConfirmProvider>
    );

    act(() => { root.render(renderWithStream('第一段')); });
    await flush();
    act(() => { root.render(renderWithStream('第一段 第二段')); });
    await flush();

    const floor1Captures = hoisted.capturedPropsByMsg.get(1) ?? [];
    expect(floor1Captures.length).toBeGreaterThanOrEqual(2);
    const first = floor1Captures[floor1Captures.length - 2];
    const second = floor1Captures[floor1Captures.length - 1];
    for (const key of Object.keys(first)) {
      expect(Object.is(first[key], second[key]), `prop "${key}" reference should remain stable`).toBe(true);
    }

    act(() => { root.unmount(); });
  });

  it('Inspector 对相同内容的 messages 新数组引用不重复打 IPC，且切对话时忽略过期异步响应', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    let resolveFirst!: (val: any) => void;
    hoisted.apiMocks.previewPrompt
      .mockImplementationOnce(() => new Promise((r) => { resolveFirst = r; }))
      .mockResolvedValueOnce({ tokens: 42, activatedWorldBook: ['新书'], messages: [] });

    const msgs1: Message[] = [
      { id: 10, chatId: 'chat-a', seq: 0, role: 'assistant', content: '你好', createdAt: 1, variables: null, swipes: null, swipeId: 0 },
    ];
    const msgs1Clone: Message[] = [{ ...msgs1[0] }];
    const chatA: ChatSummary = { ...chat, id: 'chat-a' };
    const chatB: ChatSummary = { ...chat, id: 'chat-b' };

    act(() => {
      root.render(
        <ConfirmProvider>
          <Inspector
            chat={chatA}
            card={card}
            messages={msgs1}
            generation={null}
            dialogView="prompt"
            onSaveVariables={async () => undefined}
            onOpenCardStudio={() => undefined}
            onOpenWorldbooks={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();
    expect(hoisted.apiMocks.previewPrompt).toHaveBeenCalledTimes(1);

    // 传入新数组引用但内容签名未变 → 不应重新请求
    act(() => {
      root.render(
        <ConfirmProvider>
          <Inspector
            chat={chatA}
            card={card}
            messages={msgs1Clone}
            generation={null}
            dialogView="prompt"
            onSaveVariables={async () => undefined}
            onOpenCardStudio={() => undefined}
            onOpenWorldbooks={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();
    expect(hoisted.apiMocks.previewPrompt).toHaveBeenCalledTimes(1);

    // 切换到 chatB 后旧请求才 resolve → 旧数据不得覆盖 chatB
    act(() => {
      root.render(
        <ConfirmProvider>
          <Inspector
            chat={chatB}
            card={card}
            messages={msgs1Clone}
            generation={null}
            dialogView="prompt"
            onSaveVariables={async () => undefined}
            onOpenCardStudio={() => undefined}
            onOpenWorldbooks={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();
    expect(hoisted.apiMocks.previewPrompt).toHaveBeenCalledTimes(2);

    await act(async () => {
      resolveFirst({ tokens: 9999, activatedWorldBook: ['过期旧书'], messages: [] });
      await Promise.resolve();
    });
    expect(container.textContent).not.toContain('过期旧书');
    expect(container.textContent).toContain('新书');

    act(() => { root.unmount(); });
  });

  it('MobilePluginBridge 通过 api.pluginResult 上报结果，不直接调用 @tauri-apps/api/core invoke', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    (globalThis as any).fetch = vi.fn(async () => ({ ok: false, status: 500, text: async () => '' }));

    act(() => { root.render(<MobilePluginBridge />); });
    await flush();

    const handler = hoisted.listenHandlers.get('parink-mobile-plugin-run');
    expect(handler).toBeTypeOf('function');

    await act(async () => {
      handler?.({
        payload: {
          id: 'job-1',
          pluginId: 'p1',
          source: '',
          event: 'prompt',
          payload: {},
          storage: '{}',
          policy: {},
        },
      });
      await Promise.resolve();
    });
    await flush();

    expect(hoisted.directCoreInvoke).not.toHaveBeenCalled();
    expect(hoisted.apiMocks.pluginResult).toHaveBeenCalledWith('job-1', null, expect.stringContaining('500'));

    act(() => { root.unmount(); });
  });

  it('TopBar 在 profiles 异步到达后同步刷新过滤列表与高亮索引', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    const p1: ModelProfile = {
      id: 'p1', name: '模型一', kind: 'openai', endpoint: '', model: 'gpt-4o',
      temperature: 0.7, maxTokens: 4096, updatedAt: 1,
    };
    const p2: ModelProfile = {
      id: 'p2', name: '模型二', kind: 'claude', endpoint: '', model: 'claude-3-7',
      temperature: 0.7, maxTokens: 4096, updatedAt: 2,
    };

    act(() => {
      root.render(
        <TopBar
          chat={chat}
          card={card}
          profiles={[]}
          profileId="p2"
          onProfileChange={() => undefined}
          reading={{ fontSize: 16, lineHeight: 1.7 }}
          onReadingChange={() => undefined}
          immersed={false}
          onToggleImmersed={() => undefined}
          onOpenSettings={() => undefined}
          galleryOpen={false}
          onToggleGallery={() => undefined}
          searchOpen={false}
          onToggleSearch={() => undefined}
          onOpenWorkbench={() => undefined}
          onOpenStory={() => undefined}
          onOpenDice={() => undefined}
          onFork={() => undefined}
          onExport={() => undefined}
          onExportNovel={() => undefined}
        />,
      );
    });

    const trigger = container.querySelector('#parink-topbar-model-trigger');
    act(() => { trigger.click(); });

    act(() => {
      root.render(
        <TopBar
          chat={chat}
          card={card}
          profiles={[p1, p2]}
          profileId="p2"
          onProfileChange={() => undefined}
          reading={{ fontSize: 16, lineHeight: 1.7 }}
          onReadingChange={() => undefined}
          immersed={false}
          onToggleImmersed={() => undefined}
          onOpenSettings={() => undefined}
          galleryOpen={false}
          onToggleGallery={() => undefined}
          searchOpen={false}
          onToggleSearch={() => undefined}
          onOpenWorkbench={() => undefined}
          onOpenStory={() => undefined}
          onOpenDice={() => undefined}
          onFork={() => undefined}
          onExport={() => undefined}
          onExportNovel={() => undefined}
        />,
      );
    });

    const options = container.querySelectorAll('.model-option');
    expect(options.length).toBe(2);
    expect(options[1].getAttribute('class')).toContain('active');

    act(() => { root.unmount(); });
  });

  it('MobilePluginBridge 支持 iframe step 往返与错误/卸载边界', async () => {
    const { doc, win, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    const postMessage = vi.fn();
    const origCreateElement = doc.createElement.bind(doc);
    doc.createElement = (tag: string) => {
      const node = origCreateElement(tag);
      if (tag.toLowerCase() === 'iframe') {
        node.contentWindow = { postMessage };
      }
      return node;
    };

    vi.stubGlobal('fetch', vi.fn(async () => ({
      ok: true,
      status: 200,
      text: async () => 'window.__parinkStart = () => "{}"; window.__parinkResume = () => "{}";',
    })));
    hoisted.apiMocks.pluginRequests.mockResolvedValueOnce([{ ok: true }]);

    act(() => { root.render(<MobilePluginBridge />); });
    await flush();

    const handler = hoisted.listenHandlers.get('parink-mobile-plugin-run');
    expect(handler).toBeTypeOf('function');

    await act(async () => {
      handler?.({
        payload: {
          id: 'job-2',
          pluginId: 'p2',
          source: '/*@parink*/',
          event: 'prompt',
          payload: {},
          storage: '{}',
          policy: { profileId: 'prof-1' },
        },
      });
      await Promise.resolve();
    });
    await flush();

    const iframe = body.querySelector('iframe');
    expect(iframe).not.toBeNull();
    expect(iframe.getAttribute('sandbox')).toBe('allow-scripts');

    // 第 1 步：插件请求宿主机能力 -> api.pluginRequests -> 回传 contentWindow.postMessage
    await act(async () => {
      win.dispatchEvent({
        type: 'message',
        source: iframe.contentWindow,
        data: { __parinkPlugin: 'job-2', kind: 'step', step: { done: false, requests: [{ kind: 'toast' }] } },
      });
      await Promise.resolve();
    });
    await flush();

    expect(hoisted.apiMocks.pluginRequests).toHaveBeenCalledWith('job-2', [{ kind: 'toast' }], { profileId: 'prof-1' }, 'prof-1');
    expect(postMessage).toHaveBeenCalledWith({ __parinkResume: 'job-2', responses: JSON.stringify([{ ok: true }]) }, '*');

    // 第 2 步：完成并移除隐藏 iframe
    const doneStep = { done: true, result: 'ok' };
    await act(async () => {
      win.dispatchEvent({
        type: 'message',
        source: iframe.contentWindow,
        data: { __parinkPlugin: 'job-2', kind: 'step', step: doneStep },
      });
      await Promise.resolve();
    });
    await flush();

    expect(hoisted.apiMocks.pluginResult).toHaveBeenCalledWith('job-2', JSON.stringify(doneStep), null);
    expect(body.querySelector('iframe')).toBeNull();

    // 卸载后清理监听
    act(() => { root.unmount(); });
    expect(hoisted.listenHandlers.has('parink-mobile-plugin-run')).toBe(false);
  });
});
