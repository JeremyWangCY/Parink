/**
 * 应用版本号。
 *
 * 唯一来源是 `src-tauri/tauri.conf.json` 的 `version`：`vite.config.ts` 在构建时把它注入成
 * `__APP_VERSION__`。Tauri 窗口里仍然优先用 `getVersion()`（安装包实际版本），这个常量只负责
 * 浏览器预览、IPC 不可用时的兜底，避免像以前那样在关于页写死一个过期的字符串。
 */
export const APP_VERSION: string = __APP_VERSION__;
