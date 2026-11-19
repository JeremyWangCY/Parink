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
    root: 'gorp-topbar',
    brand: 'gorp-topbar-brand',
    context: 'gorp-topbar-context',
    modelTrigger: 'gorp-topbar-model-trigger',
    modelPopover: 'gorp-topbar-model-popover',
    modelSearch: 'gorp-topbar-model-search',
    readingTrigger: 'gorp-topbar-reading-trigger',
    readingPopover: 'gorp-topbar-reading-popover',
    moreTrigger: 'gorp-topbar-more-trigger',
    moreMenu: 'gorp-topbar-more-menu',
    settings: 'gorp-topbar-settings',
    winMinimize: 'gorp-topbar-win-min',
    winMaximize: 'gorp-topbar-win-max',
    winClose: 'gorp-topbar-win-close',
  },
  sidebar: {
    root: 'gorp-sidebar',
    newChat: 'gorp-sidebar-new-chat',
    importCard: 'gorp-sidebar-import-card',
    settings: 'gorp-sidebar-settings',
    worldbooks: 'gorp-sidebar-worldbooks',
    search: 'gorp-sidebar-search',
    cards: 'gorp-sidebar-cards',
    chats: 'gorp-sidebar-chats',
  },
  chat: {
    root: 'gorp-chat',
    empty: 'gorp-chat-empty',
    search: 'gorp-chat-search',
    messages: 'gorp-chat-messages',
    loadOlder: 'gorp-chat-load-older',
    composer: 'gorp-chat-composer',
    send: 'gorp-chat-send',
    stop: 'gorp-chat-stop',
    webSearch: 'gorp-chat-web-search',
    galleryDrawer: 'gorp-chat-gallery-drawer',
  },
  inspector: {
    root: 'gorp-inspector',
    tabs: 'gorp-inspector-tabs',
    tabPrefix: 'gorp-inspector-tab-',
    content: 'gorp-inspector-content',
    variables: 'gorp-inspector-variables',
    saveVariables: 'gorp-inspector-save-variables',
    settleMvu: 'gorp-inspector-settle-mvu',
  },
  settings: {
    root: 'gorp-settings',
    nav: 'gorp-settings-nav',
    tabPrefix: 'gorp-settings-tab-',
    main: 'gorp-settings-main',
    close: 'gorp-settings-close',
  },
  workbench: {
    root: 'gorp-workbench',
    init: 'gorp-workbench-init',
    resume: 'gorp-workbench-resume',
    restart: 'gorp-workbench-restart',
    close: 'gorp-workbench-close',
    steps: 'gorp-workbench-steps',
    stepPrefix: 'gorp-workbench-step-',
    request: 'gorp-workbench-request',
    save: 'gorp-workbench-save',
  },
} as const;
