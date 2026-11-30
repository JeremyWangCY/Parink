/// <reference types="vite/client" />

/** 构建时由 vite.config.ts 从 src-tauri/tauri.conf.json 注入，浏览器预览和 Tauri 包内是同一个值。 */
declare const __APP_VERSION__: string;

interface Window {
  __TAURI_INTERNALS__?: unknown;
}
