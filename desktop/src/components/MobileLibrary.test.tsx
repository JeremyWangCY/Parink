import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { __resetBackStackForTest } from '../lib/backStack';
import { flushPromises, installMiniDom, setMiniInputValue } from '../test/setupDom';
import type { CardSummary, ChatSummary } from '../types';

const apiMocks = vi.hoisted(() => ({
  listWorldbooks: vi.fn(async () => [{ name: '旧城设定', entries: 3 }]),
  writeWorldbook: vi.fn(async (name: string) => ({ name, entries: [] })),
  deleteWorldbook: vi.fn(async () => true),
}));

vi.mock('../lib/api', () => ({
  api: apiMocks,
}));

import { ConfirmProvider } from './ConfirmDialog';
import { MobileLibrary } from './MobileLibrary';

const sampleCards: CardSummary[] = [
  {
    id: 'card-1',
    name: '林雾',
    creator: '作者A',
    tags: ['奇幻', '悬疑'],
    hasCover: false,
    sourceSha256: 's1',
    cardSha256: 'c1',
    importedAt: 1000,
    updatedAt: 2000,
  },
  {
    id: 'card-2',
    name: '苏砚',
    creator: '作者B',
    tags: ['都市'],
    hasCover: false,
    sourceSha256: 's2',
    cardSha256: 'c2',
    importedAt: 1000,
    updatedAt: 1500,
  },
];

const sampleChats: ChatSummary[] = [
  {
    id: 'chat-1',
    cardId: 'card-1',
    title: '雨夜茶馆',
    openingId: 'primary',
    createdAt: 1000,
    updatedAt: 3000,
    preview: '铜铃响过三声',
    floors: 5,
  },
];

describe('MobileLibrary 移动端主界面', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    __resetBackStackForTest();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('支持底栏四分页切换、角色卡搜索、世界书创建及系统返回栈逐层回退', async () => {
    const { doc, win, body } = installMiniDom({ matchesMobile: true });
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    const onOpenCard = vi.fn();
    const onSelectChat = vi.fn();
    const onOpenWorkbench = vi.fn();
    const onOpenWorldbook = vi.fn();
    const onOpenSettings = vi.fn();
    const notify = vi.fn();

    act(() => {
      root.render(
        <ConfirmProvider>
          <MobileLibrary
            cards={sampleCards}
            covers={{}}
            recentChats={sampleChats}
            selectedCardId="card-1"
            onOpenCard={onOpenCard}
            onSelectChat={onSelectChat}
            onNewChat={vi.fn()}
            onOpenWorkbench={onOpenWorkbench}
            onImport={vi.fn()}
            onEditCard={vi.fn()}
            onDeleteCard={vi.fn()}
            onOpenWorldbook={onOpenWorldbook}
            onOpenSettings={onOpenSettings}
            notify={notify}
          />
        </ConfirmProvider>,
      );
    });
    await flushPromises();

    // 默认在「角色卡」tab，显示继续上次 + 角色卡列表
    expect(container.textContent).toContain('继续上次');
    expect(container.textContent).toContain('林雾');
    expect(container.textContent).toContain('苏砚');

    // 搜索过滤角色卡
    const searchInput = container.querySelector('.mobile-search-box input');
    setMiniInputValue(searchInput, '都市');
    expect(container.textContent).toContain('苏砚');
    expect(container.textContent).not.toContain('林雾 · 作者A');

    // 切到「对话」tab
    const navBtns = container.querySelectorAll('.mobile-bottom-nav button');
    expect(navBtns.length).toBe(4);
    act(() => { navBtns[0].click(); });
    expect(container.textContent).toContain('雨夜茶馆');

    // 切到「工作台」tab 并点击卡片进入工作台
    act(() => { navBtns[2].click(); });
    const benchBtn = container.querySelector('.mobile-chat-row');
    act(() => { benchBtn.click(); });
    expect(onOpenWorkbench).toHaveBeenCalledWith(sampleCards[0]);

    // 切到「世界书」tab，触发加载并新建世界书
    act(() => { navBtns[3].click(); });
    await flushPromises();
    expect(apiMocks.listWorldbooks).toHaveBeenCalledTimes(1);
    expect(container.textContent).toContain('旧城设定');

    const openCreate = container.querySelector('.mobile-book-toolbar button');
    act(() => { openCreate.click(); });
    const newBookInput = container.querySelector('.mobile-book-create input');
    setMiniInputValue(newBookInput, '新世界观');
    const createBtn = container.querySelectorAll('button').find((b: any) => b.textContent.includes('创建'));
    act(() => { createBtn.click(); });
    await flushPromises();
    expect(apiMocks.writeWorldbook).toHaveBeenCalledWith('新世界观', []);
    expect(onOpenWorldbook).toHaveBeenCalledWith('新世界观');

    // 打开左侧抽屉：先按返回关抽屉，再按返回退回「角色卡」首页
    const menuBtn = container.querySelector('[aria-label="打开菜单与设置"]');
    act(() => { menuBtn.click(); });
    expect(container.querySelector('.mobile-drawer')).not.toBeNull();

    act(() => { win.dispatchEvent({ type: 'popstate' }); });
    await flushPromises();
    expect(container.querySelector('.mobile-drawer')).toBeNull();
    expect(container.querySelector('.mobile-appbar')?.textContent).toContain('世界书');

    act(() => { win.dispatchEvent({ type: 'popstate' }); });
    await flushPromises();
    expect(container.querySelector('.mobile-appbar')?.textContent).toContain('角色卡');

    // 从抽屉点击「日志」跳转到设置中心对应页签
    act(() => { menuBtn.click(); });
    const logsEntry = container.querySelectorAll('.mobile-drawer button').find((b: any) => b.textContent.includes('日志'));
    act(() => { logsEntry.click(); });
    expect(onOpenSettings).toHaveBeenCalledWith('logs');

    act(() => { root.unmount(); });
  });

  it('左侧抽屉按 Esc 能关掉（与系统返回键成对，0.4 走查阻断项）', async () => {
    const { body } = installMiniDom({ matchesMobile: true });
    const win = body.ownerDocument.defaultView;
    const container = body.ownerDocument.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const noop = vi.fn();

    act(() => {
      root.render(
        <ConfirmProvider>
          <MobileLibrary
            cards={sampleCards} covers={{}} recentChats={sampleChats} selectedCardId="card-1"
            onOpenCard={noop} onSelectChat={noop} onNewChat={noop} onOpenWorkbench={noop}
            onImport={noop} onEditCard={noop} onDeleteCard={noop} onOpenWorldbook={noop}
            onOpenSettings={noop}
          />
        </ConfirmProvider>,
      );
    });
    await flushPromises();

    const menuBtn = container.querySelector('[aria-label="打开菜单与设置"]');
    act(() => { menuBtn.click(); });
    expect(container.querySelector('.mobile-drawer')).not.toBeNull();

    // 只按 Esc（不碰 popstate）：抽屉必须关掉，否则桌面端/浏览器里没有退出路径
    act(() => {
      win.dispatchEvent({ type: 'keydown', key: 'Escape' });
    });
    await flushPromises();
    expect(container.querySelector('.mobile-drawer')).toBeNull();

    act(() => { root.unmount(); });
  });
});
