/**
 * 内置联网搜索插件（web-search）前端共享常量与渲染判定。
 *
 * 输入框附近的联网入口只在插件处于启用状态时渲染；禁用或状态未知时
 * 组件根本不存在（不是 disabled 隐藏）。
 */
export const WEB_SEARCH_PLUGIN_ID = 'web-search';

/** 输入框联网入口是否可见：仅后端明确回传 enabled=true 才渲染。 */
export function shouldShowWebSearchEntry(enabled: boolean | null | undefined): boolean {
  return enabled === true;
}
