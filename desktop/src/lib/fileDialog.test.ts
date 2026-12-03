import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const dialogMocks = vi.hoisted(() => ({
  open: vi.fn(),
  save: vi.fn(),
}));

vi.mock('@tauri-apps/plugin-dialog', () => dialogMocks);

import { pickFile, saveDialog, WEB_BRIDGE_FILE_DIALOG_NOTICE } from './fileDialog';

describe('fileDialog in local Web Bridge (__PARINK_WEB__) mode', () => {
  const origWindow = globalThis.window;

  beforeEach(() => {
    vi.clearAllMocks();
  });

  afterEach(() => {
    if (origWindow === undefined) {
      vi.unstubAllGlobals();
    } else {
      vi.stubGlobal('window', origWindow);
    }
  });

  it('returns null and dispatches a user-facing notice instead of invoking Tauri dialog in __PARINK_WEB__ mode', async () => {
    const notices: string[] = [];
    const fakeWin = {
      __PARINK_WEB__: true,
      location: { search: '' },
      dispatchEvent: (event: Event & { detail?: string }) => {
        if (event.type === 'parink:notice' && typeof event.detail === 'string') {
          notices.push(event.detail);
        }
        return true;
      },
    };
    vi.stubGlobal('window', fakeWin);

    await expect(saveDialog({ defaultPath: 'book.epub' })).resolves.toBeNull();
    await expect(pickFile({ multiple: false })).resolves.toBeNull();

    expect(dialogMocks.save).not.toHaveBeenCalled();
    expect(dialogMocks.open).not.toHaveBeenCalled();
    expect(notices).toEqual([WEB_BRIDGE_FILE_DIALOG_NOTICE, WEB_BRIDGE_FILE_DIALOG_NOTICE]);
  });

  it('delegates to Tauri plugin-dialog when running outside __PARINK_WEB__', async () => {
    vi.stubGlobal('window', { location: { search: '' } });
    dialogMocks.save.mockResolvedValue('C:/out/demo.epub');
    dialogMocks.open.mockResolvedValue('C:/in/card.png');

    await expect(saveDialog({ defaultPath: 'demo.epub' })).resolves.toBe('C:/out/demo.epub');
    await expect(pickFile({ multiple: false })).resolves.toBe('C:/in/card.png');
    expect(dialogMocks.save).toHaveBeenCalledTimes(1);
    expect(dialogMocks.open).toHaveBeenCalledTimes(1);
  });
});
