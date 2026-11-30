import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const apiMocks = vi.hoisted(() => ({
  textDiff: vi.fn(async () => []),
  storyGet: vi.fn(async () => ({ threads: [], clues: [], options: [] })),
  listPlotThreads: vi.fn(async () => []),
  readCard: vi.fn(),
  cardSettingsGet: vi.fn(),
  cardSettingsSave: vi.fn(),
  workbenchProfile: vi.fn(async () => null),
  listSheets: vi.fn(async () => []),
  sheetDetail: vi.fn(async () => []),
  listProfiles: vi.fn(async () => []),
  cardCover: vi.fn(async () => null),
  getWorldbookBinding: vi.fn(async () => ({ primary: null, additional: [] })),
  setWorldbookBinding: vi.fn(async (_id: string, b: unknown) => b),
  listWorldbooks: vi.fn(async () => []),
  listWritingSkills: vi.fn(async () => ({ catalog: [], enabled: [] })),
  listImageStyles: vi.fn(async () => []),
  settingsBundle: vi.fn(async () => ({})),
}));

vi.mock('../lib/api', () => ({
  api: apiMocks,
}));

vi.mock('@tauri-apps/plugin-dialog', () => ({
  open: vi.fn(async () => null),
  save: vi.fn(async () => null),
}));

import { buildFrameDocument, hitRectsToClipPath } from '../lib/cardFrames';
import { ReviewDialog } from './ReviewDialog';
import { StoryPanel } from './StoryPanel';
import { installMiniDom } from '../test/setupDom';


const flush = async () => {
  for (let i = 0; i < 6; i++) {
    await act(async () => { await Promise.resolve(); });
  }
};

describe('Wave 4 parity helpers & components', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('builds safe CardFrame documents and CSS hit clip-paths', () => {
    const doc = buildFrameDocument({
      html: '<html><head><title>UI</title></head><body><script>const s = "</script>";</script></body></html>',
      data: { charName: '艾琳', bad: '</script>' },
      scripts: ['window.__helperLoaded = true;'],
      frameId: 'f-1',
    });
    expect(doc).toContain('window.__parink=');
    expect(doc).toContain('<\\/script>');
    expect(doc).toContain('window.ParinkHost=');
    expect(doc.indexOf('window.ParinkHost=')).toBeLessThan(doc.indexOf('window.__helperLoaded'));

    const layerDoc = buildFrameDocument({
      html: '',
      data: { chatId: 'c1' },
      scripts: ['/*r*/'],
      frameId: 'f-2',
      helpers: [{ name: 'HUD', code: 'const schema = z.object({});', buttons: ['打开面板'] }],
      layer: '/*layer*/',
    });
    expect(layerDoc).toContain('__parinkZod()');
    expect(layerDoc).toContain('__parinkScriptBegin("HUD",["打开面板"])');

    expect(hitRectsToClipPath([])).toBeUndefined();
    expect(hitRectsToClipPath([{ x: 10, y: 20, w: 100, h: 40 }])).toBe('path("M10 20H110V60H10Z")');
  });

  it('shows ReviewDialog rewrite button only on last floor with issues and triggers callbacks', async () => {
    const { body } = installMiniDom();
    const rootEl = body.ownerDocument.createElement('div');
    body.appendChild(rootEl);
    const root = createRoot(rootEl);

    const onApply = vi.fn(async () => {});
    const onRestore = vi.fn(async () => {});
    const onRewrite = vi.fn(async () => {});
    const onRerun = vi.fn(async () => {});
    const record = {
      messageId: 7,
      chatId: 'c1',
      original: '初稿',
      revised: '终稿',
      score: 5,
      issues: ['角色OOC', '节奏过快'],
      fixes: [],
      applied: 0,
      at: 1,
      model: 'gpt-4o',
    };

    act(() => {
      root.render(
        <ReviewDialog
          open
          record={record}
          isLastFloor={false}
          onClose={() => {}}
          onApply={onApply}
          onRestore={onRestore}
          onRewrite={onRewrite}
          onRerun={onRerun}
        />,
      );
    });
    await flush();
    expect(rootEl.textContent).not.toContain('按问题重写');
    expect(rootEl.textContent).toContain('重新评审');

    act(() => {
      root.render(
        <ReviewDialog
          open
          record={record}
          isLastFloor
          onClose={() => {}}
          onApply={onApply}
          onRestore={onRestore}
          onRewrite={onRewrite}
          onRerun={onRerun}
        />,
      );
    });
    await flush();

    const rewriteBtn = rootEl.querySelectorAll('button').find((b: any) => b.textContent === '按问题重写');
    expect(rewriteBtn).toBeTruthy();
    await act(async () => { rewriteBtn.click(); await Promise.resolve(); });
    expect(onRewrite).toHaveBeenCalledWith('角色OOC；节奏过快');

    act(() => root.unmount());
  });

  it('renders StoryPanel threads and clues cleanly', async () => {
    const { body } = installMiniDom();
    const rootEl = body.ownerDocument.createElement('div');
    body.appendChild(rootEl);
    const root = createRoot(rootEl);

    const notify = vi.fn();
    act(() => {
      root.render(<StoryPanel open chatId="c1" onClose={() => {}} notify={notify} />);
    });
    await flush();

    expect(rootEl.textContent).toContain('剧情线程');
    expect(rootEl.textContent).toContain('伏笔与线索');
    expect(rootEl.textContent).not.toContain('绑定剧本');

    act(() => root.unmount());
  });
});
