/**
 * 稳定 UIA / 无障碍自动化标识（issue #23）。
 *
 * WebView2（Chromium）会把 HTML `id` 映射为 Windows UI Automation 的 `AutomationId`，
 * 把 `aria-label`（或控件可见文本）映射为 UIA `Name`。
 * 同时附带 `data-testid` 供前端单测复用；不渲染任何可见元素，不向生产 UI 暴露调试入口。
 */

export interface UiaAttrs {
  id: string;
  'data-testid': string;
  'aria-label'?: string;
}

export function uia(id: string, label?: string): UiaAttrs {
  return label
    ? { id, 'data-testid': id, 'aria-label': label }
    : { id, 'data-testid': id };
}

/** 六大核心区域的最小稳定 AutomationId 清单，供 UIA 脚本与回归测试共同校验。 */
export const UIA_IDS = {
  topbar: {
    root: 'parink-topbar',
    brand: 'parink-topbar-brand',
    context: 'parink-topbar-context',
    modelTrigger: 'parink-topbar-model-trigger',
    modelPopover: 'parink-topbar-model-popover',
    modelSearch: 'parink-topbar-model-search',
    readingTrigger: 'parink-topbar-reading-trigger',
    readingPopover: 'parink-topbar-reading-popover',
    moreTrigger: 'parink-topbar-more-trigger',
    moreMenu: 'parink-topbar-more-menu',
    settings: 'parink-topbar-settings',
    winMinimize: 'parink-topbar-win-min',
    winMaximize: 'parink-topbar-win-max',
    winClose: 'parink-topbar-win-close',
  },
  sidebar: {
    root: 'parink-sidebar',
    nav: 'parink-sidebar-nav',
    navPrefix: 'parink-sidebar-nav-',
    newChat: 'parink-sidebar-new-chat',
    importCard: 'parink-sidebar-import-card',
    settings: 'parink-sidebar-settings',
    search: 'parink-sidebar-search',
    cards: 'parink-sidebar-cards',
    chats: 'parink-sidebar-chats',
    bench: 'parink-sidebar-bench',
    books: 'parink-sidebar-books',
  },
  chat: {
    root: 'parink-chat',
    empty: 'parink-chat-empty',
    search: 'parink-chat-search',
    messages: 'parink-chat-messages',
    loadOlder: 'parink-chat-load-older',
    composer: 'parink-chat-composer',
    send: 'parink-chat-send',
    stop: 'parink-chat-stop',
    galleryDrawer: 'parink-chat-gallery-drawer',
  },
  inspector: {
    root: 'parink-inspector',
    tabs: 'parink-inspector-tabs',
    tabPrefix: 'parink-inspector-tab-',
    content: 'parink-inspector-content',
    variables: 'parink-inspector-variables',
    saveVariables: 'parink-inspector-save-variables',
    settleMvu: 'parink-inspector-settle-mvu',
  },
  settings: {
    root: 'parink-settings',
    nav: 'parink-settings-nav',
    tabPrefix: 'parink-settings-tab-',
    main: 'parink-settings-main',
    close: 'parink-settings-close',
  },
  workbench: {
    root: 'parink-workbench',
    init: 'parink-workbench-init',
    resume: 'parink-workbench-resume',
    restart: 'parink-workbench-restart',
    close: 'parink-workbench-close',
    steps: 'parink-workbench-steps',
    stepPrefix: 'parink-workbench-step-',
    request: 'parink-workbench-request',
    save: 'parink-workbench-save',
  },
} as const;
