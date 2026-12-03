import { open as tauriOpen, save as tauriSave } from '@tauri-apps/plugin-dialog';
import type {
  OpenDialogOptions,
  OpenDialogReturn,
  SaveDialogOptions,
} from '@tauri-apps/plugin-dialog';
import { isBrowserPreview } from './previewMock';

/**
 * 文件对话框的统一入口。
 *
 * Tauri 的 dialog 插件走 `plugin:dialog|save` 这类命令，浏览器预览（`?preview=1`）里没有
 * Tauri 内核，直接调用会抛 `Cannot read properties of undefined (reading 'invoke')`，
 * 于是导出面板 / 备份面板在预览下点一下就报错，走查只能做静态核对（守关 0.4 走查）。
 *
 * 预览模式下返回一个可预期的假路径：导出流程能继续跑到 mock 命令，面板、热区、
 * 按钮状态都能在浏览器里实量。真实桌面端仍然走 Tauri 原生对话框。
 *
 * 单测里 `MODE === 'test'`，继续走真实模块（用例会 mock 它并断言调用次数）。
 */

function inBrowserPreview(): boolean {
  return isBrowserPreview() && import.meta.env.MODE !== 'test';
}

function inWebBridgeWithoutTauri(): boolean {
  if (typeof window === 'undefined') return false;
  const win = window as unknown as { __PARINK_WEB__?: boolean; __TAURI_INTERNALS__?: unknown };
  return Boolean(win.__PARINK_WEB__) && !win.__TAURI_INTERNALS__;
}

export const WEB_BRIDGE_FILE_DIALOG_NOTICE = '浏览器模式暂不支持系统文件对话框，请在桌面端窗口操作';

function notifyWebBridgeUnsupported(): void {
  if (typeof window === 'undefined' || typeof window.dispatchEvent !== 'function') return;
  try {
    const event = typeof CustomEvent === 'function'
      ? new CustomEvent('parink:notice', { detail: WEB_BRIDGE_FILE_DIALOG_NOTICE })
      : ({ type: 'parink:notice', detail: WEB_BRIDGE_FILE_DIALOG_NOTICE } as unknown as Event);
    window.dispatchEvent(event);
  } catch {
    // 忽略受限环境下的事件派发异常
  }
}

const PREVIEW_DIR = 'preview';

function previewPath(defaultPath?: string): string {
  const name = (defaultPath ?? 'parink-preview').split(/[\\/]/).pop() || 'parink-preview';
  return `${PREVIEW_DIR}/${name}`;
}

export async function saveDialog(options?: SaveDialogOptions): Promise<string | null> {
  if (inBrowserPreview()) return previewPath(options?.defaultPath);
  if (inWebBridgeWithoutTauri()) {
    notifyWebBridgeUnsupported();
    return null;
  }
  return tauriSave(options);
}

// 返回值类型跟着 options 走（`multiple: false` 时是 `string | null`），与原生 `open` 一致，
// 调用点就不用再自己收敛联合类型。
export async function pickFile<T extends OpenDialogOptions>(
  options?: T,
): Promise<OpenDialogReturn<T>> {
  // 预览下没有真实文件系统：返回 null 等价于用户取消，调用方本来就有这条分支。
  if (inBrowserPreview()) return null as OpenDialogReturn<T>;
  if (inWebBridgeWithoutTauri()) {
    notifyWebBridgeUnsupported();
    return null as OpenDialogReturn<T>;
  }
  return tauriOpen(options);
}
