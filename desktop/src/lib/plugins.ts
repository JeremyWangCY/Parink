/**
 * 内置插件 id 清单：与后端首启播种的插件文档保持一致。
 *
 * 插件列表里用 `isBuiltinPluginId` 给这些条目加「内置」标识，避免和用户
 * 导入的自定义插件混在一起看不出来源。
 */
export const Z_ILLUSTRATION_PLUGIN_ID = 'z-illustration';
export const WEB_SEARCH_PLUGIN_ID = 'web-search';

const BUILTIN_PLUGIN_IDS = new Set<string>([
  Z_ILLUSTRATION_PLUGIN_ID,
  WEB_SEARCH_PLUGIN_ID,
]);

export function isBuiltinPluginId(id: string): boolean {
  return BUILTIN_PLUGIN_IDS.has(id);
}
