import { describe, expect, it } from 'vitest';
import { shouldShowWebSearchEntry, WEB_SEARCH_PLUGIN_ID } from './webSearch';

describe('联网搜索插件输入框入口渲染判定', () => {
  it('插件启用时渲染联网入口', () => {
    expect(shouldShowWebSearchEntry(true)).toBe(true);
  });

  it('插件禁用时不渲染联网入口', () => {
    expect(shouldShowWebSearchEntry(false)).toBe(false);
  });

  it('启用状态未知（null / undefined）时也不渲染入口', () => {
    expect(shouldShowWebSearchEntry(null)).toBe(false);
    expect(shouldShowWebSearchEntry(undefined)).toBe(false);
  });

  it('插件 id 与后端内置插件一致', () => {
    expect(WEB_SEARCH_PLUGIN_ID).toBe('web-search');
  });
});
