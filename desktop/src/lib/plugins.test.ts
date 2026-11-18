import { describe, expect, it } from 'vitest';
import { isBuiltinPluginId, WEB_SEARCH_PLUGIN_ID, Z_ILLUSTRATION_PLUGIN_ID } from './plugins';

describe('内置插件标识', () => {
  it('联网搜索与 z插图 都识别为内置插件', () => {
    expect(isBuiltinPluginId(WEB_SEARCH_PLUGIN_ID)).toBe(true);
    expect(isBuiltinPluginId(Z_ILLUSTRATION_PLUGIN_ID)).toBe(true);
  });

  it('自定义插件 id 不误判为内置', () => {
    expect(isBuiltinPluginId('smoke-test')).toBe(false);
    expect(isBuiltinPluginId('')).toBe(false);
  });
});
