import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const apiMocks = vi.hoisted(() => ({
  listWritingSkills: vi.fn(),
  saveWritingSkills: vi.fn(),
  pluginSetEnabled: vi.fn(),
  readPlugin: vi.fn(),
  webSearchConfig: vi.fn(),
  settingsBundle: vi.fn(),
  listPresets: vi.fn(),
  presetDetail: vi.fn(),
  listSheets: vi.fn(),
  sheetDetail: vi.fn(),
  listStyles: vi.fn(),
  listPlugins: vi.fn(),
  listImageStyles: vi.fn(),
  readCard: vi.fn(),
  cardSettingsGet: vi.fn(),
  listProfiles: vi.fn(),
  cardCover: vi.fn(),
  getWorldbookBinding: vi.fn(),
  setWorldbookBinding: vi.fn(),
  listWorldbooks: vi.fn(),
  readWorldbook: vi.fn(),
  worldbookUsage: vi.fn(),
  exportSelectedBundle: vi.fn(),
}));

vi.mock('../lib/api', () => ({
  api: apiMocks,
}));

vi.mock('@tauri-apps/api/app', () => ({
  getVersion: vi.fn(async () => '0.2.0'),
}));

vi.mock('@tauri-apps/plugin-dialog', () => ({
  open: vi.fn(async () => null),
  save: vi.fn(async () => null),
}));

import { ConfirmProvider } from './ConfirmDialog';
import { WorldEntryFields } from './WorldEntryFields';
import { ExportPanel } from './ExportPanel';
import { CardStudio } from './CardStudio';
import { WorldbookLibrary } from './WorldbookLibrary';
import { SettingsCenter } from './SettingsCenter';
import type { WorldEntry } from '../types';
import { installMiniDom } from '../test/setupDom';


const flush = async () => {
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();
  });
};

describe('剩余布尔开关与多选分组控件统一回归', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    apiMocks.settingsBundle.mockResolvedValue({});
    apiMocks.listPresets.mockResolvedValue([]);
    apiMocks.presetDetail.mockResolvedValue(null);
    apiMocks.listSheets.mockResolvedValue([]);
    apiMocks.sheetDetail.mockResolvedValue([]);
    apiMocks.listStyles.mockResolvedValue([]);
    apiMocks.listPlugins.mockResolvedValue([]);
    apiMocks.listImageStyles.mockResolvedValue([]);
    apiMocks.listWritingSkills.mockResolvedValue({ catalog: [], enabled: [] });
    apiMocks.saveWritingSkills.mockResolvedValue(undefined);
    apiMocks.webSearchConfig.mockResolvedValue({
      enabled: false, endpoint: '', maxResults: 8, region: 'zh-CN', timeoutSecs: 20, keyPresent: false,
    });
  });

  afterEach(() => {
    delete (globalThis as any).window;
    delete (globalThis as any).document;
  });

  it('WorldEntryFields 四个布尔标志全部使用 Switch，不含原生 checkbox', () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onPatch = vi.fn();
    const entry: WorldEntry = {
      id: 1, comment: '测试条目', keys: ['酒馆'], secondaryKeys: ['夜色'],
      content: '正文', enabled: true, constant: false, selective: false,
      insertionOrder: 10, position: 'before_char',
      raw: { extensions: { depth: 4, role: 0, ignore_budget: false } },
    };

    act(() => { root.render(<WorldEntryFields entry={entry} onPatch={onPatch} />); });
    expect(container.querySelectorAll('input[type="checkbox"]')).toHaveLength(0);
    // 默认精简模式折叠高级触发区，点击展开后应同样全部使用 Switch 且无原生 checkbox
    const advToggle = container.querySelector('.world-advanced-toggle') as HTMLElement | null;
    expect(advToggle).toBeTruthy();
    act(() => { advToggle!.click(); });
    expect(container.querySelectorAll('input[type="checkbox"]')).toHaveLength(0);
    const switches = container.querySelectorAll('[role="switch"]');
    expect(switches.map((el: any) => el.getAttribute('aria-label'))).toEqual([
      '启用', '需要次关键词',
    ]);

    act(() => { switches[0].click(); });
    expect(onPatch).toHaveBeenCalledWith({ enabled: false });

    const triggerGroup = container.querySelector('[role="radiogroup"][aria-label="触发方式"]');
    expect(triggerGroup).toBeTruthy();
    const constantRadio = triggerGroup?.querySelectorAll('[role="radio"]')[0];
    expect(constantRadio).toBeTruthy();
    act(() => { (constantRadio as HTMLElement).click(); });
    expect(onPatch).toHaveBeenCalledWith({ constant: true });

    act(() => { switches[1].click(); });
    expect(onPatch).toHaveBeenCalledWith({ selective: true });

    act(() => { root.unmount(); });
  });

  it('PluginsPanel 插件列表开关（含 web-search）使用统一 Switch，点击名称不误触开关', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    apiMocks.listPlugins.mockResolvedValue([
      { id: 'web-search', name: '联网搜索', updatedAt: 1, enabled: false },
      { id: 'custom-note', name: '自定义便签', updatedAt: 2, enabled: true },
    ]);
    apiMocks.readPlugin.mockResolvedValue(JSON.stringify({ source: '/*@parink {"id":"web-search"} */', enabled: false }));
    apiMocks.pluginSetEnabled.mockResolvedValue({ id: 'web-search', name: '联网搜索', updatedAt: 3, enabled: true });

    act(() => {
      root.render(
        <ConfirmProvider>
          <SettingsCenter
            open={true}
            profiles={[]}
            chatId={null}
            profileId=""
            onProfileChange={() => undefined}
            onClose={() => undefined}
            onSavedProfile={() => undefined}
            onProfilesChanged={() => undefined}
            notify={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();

    const navBtn = container.querySelectorAll('.settings-rail nav button').find((b: any) => b.textContent.includes('插件'));
    act(() => { navBtn.click(); });
    await flush();

    expect(container.querySelectorAll('input[type="checkbox"]')).toHaveLength(0);
    const switches = container.querySelectorAll('[role="switch"]');
    expect(switches.map((s: any) => s.getAttribute('aria-label'))).toEqual([
      '记录表工具', '骰子工具', '启用 联网搜索', '启用 自定义便签',
    ]);

    const expandBtn = container.querySelectorAll('.plugin-collapsible-title').find((b: any) => b.textContent.includes('联网搜索'));
    act(() => { expandBtn.click(); });
    await flush();
    expect(apiMocks.pluginSetEnabled).not.toHaveBeenCalled();

    const webSearchSwitch = switches.find((s: any) => s.getAttribute('aria-label') === '启用 联网搜索');
    act(() => { webSearchSwitch.click(); });
    await flush();
    expect(apiMocks.pluginSetEnabled).toHaveBeenCalledWith('web-search', true);

    act(() => { root.unmount(); });
  });

  it('WritingPanel 阶段 Skill 使用 MultiSelect，保留跨阶段已启用项', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    apiMocks.listWritingSkills.mockResolvedValue({
      catalog: [
        { name: '写景细节', description: '环境刻画', body: '...', builtin: true, stage: 'write' },
        { name: '雨夜氛围', description: '自定义', body: '...', builtin: false, stage: 'write' },
        { name: '逻辑审校', description: '评审用', body: '...', builtin: true, stage: 'review' },
      ],
      enabled: ['逻辑审校'],
    });

    act(() => {
      root.render(
        <ConfirmProvider>
          <SettingsCenter
            open={true}
            profiles={[]}
            chatId={null}
            profileId=""
            onProfileChange={() => undefined}
            onClose={() => undefined}
            onSavedProfile={() => undefined}
            onProfilesChanged={() => undefined}
            notify={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();

    const writingTab = container.querySelectorAll('.settings-rail nav button').find((b: any) => b.textContent.includes('写作'));
    act(() => { writingTab.click(); });
    await flush();

    expect(container.querySelectorAll('input[type="checkbox"]')).toHaveLength(0);
    const listbox = container.querySelector('[role="listbox"]');
    expect(listbox.getAttribute('aria-multiselectable')).toBe('true');
    const options = listbox.querySelectorAll('[role="option"]');
    expect(options).toHaveLength(2);

    act(() => { options[0].click(); });
    await flush();
    expect(apiMocks.saveWritingSkills).toHaveBeenCalledWith(
      [expect.objectContaining({ name: '雨夜氛围' })],
      ['逻辑审校', '写景细节'],
    );

    act(() => { root.unmount(); });
  });

  it('ExportPanel、CardStudio 绑定与 WorldbookLibrary 绑定均使用 MultiSelect 且无原生 checkbox', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    // 1. ExportPanel
    act(() => {
      root.render(
        <ConfirmProvider>
          <ExportPanel notify={() => undefined} />
        </ConfirmProvider>,
      );
    });
    expect(container.querySelectorAll('input[type="checkbox"]')).toHaveLength(0);
    const exportListbox = container.querySelector('[role="listbox"]');
    expect(exportListbox.getAttribute('aria-multiselectable')).toBe('true');
    expect(exportListbox.querySelectorAll('[role="option"]')).toHaveLength(5);

    // 2. CardStudio world tab
    apiMocks.readCard.mockResolvedValue({
      id: 'card-1', name: '艾拉', spec: 'chara_card_v2', description: '', personality: '',
      scenario: '', firstMes: '你好', mesExample: '', systemPrompt: '', postHistoryInstructions: '',
      creatorNotes: '', creator: '', characterVersion: '', tags: [], alternateGreetings: [],
      book: { name: '主书', scanDepth: 2, tokenBudget: 0, recursive: false, entries: [{ id: 1, comment: '条目1', keys: ['a'], secondaryKeys: [], content: 'c', enabled: true, constant: false, selective: false, insertionOrder: 1, position: 'before_char', raw: {} }] },
      extensions: {}, raw: {},
    });
    apiMocks.cardSettingsGet.mockResolvedValue({
      window: null, wordsMin: null, wordsMax: null, person: null, checks: null, summaryEvery: null, autoIllustrate: null,
      stageModels: { plan: null, write: null, update: null, review: null, image: null },
    });
    apiMocks.listProfiles.mockResolvedValue([]);
    apiMocks.cardCover.mockResolvedValue(null);
    apiMocks.getWorldbookBinding.mockResolvedValue({ primary: '主书', additional: [] });
    apiMocks.setWorldbookBinding.mockResolvedValue({ primary: '主书', additional: ['附书'] });
    apiMocks.listWorldbooks.mockResolvedValue([
      { name: '主书', entries: 1, updatedAt: 1 },
      { name: '附书', entries: 2, updatedAt: 2 },
    ]);

    act(() => {
      root.render(
        <ConfirmProvider>
          <CardStudio
            open={true}
            cardId="card-1"
            onClose={() => undefined}
            onChanged={() => undefined}
            onReload={async () => undefined}
            notify={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();

    const worldNav = container.querySelectorAll('.card-studio-rail nav button').find((b: any) => b.textContent.includes('世界书'));
    act(() => { worldNav.click(); });
    await flush();

    expect(container.querySelectorAll('input[type="checkbox"]')).toHaveLength(0);
    const cardWorldListbox = container.querySelector('.world-binding [role="listbox"]');
    expect(cardWorldListbox.getAttribute('aria-multiselectable')).toBe('true');
    const cardWorldOptions = cardWorldListbox.querySelectorAll('[role="option"]');
    expect(cardWorldOptions[0].getAttribute('aria-disabled')).toBe('true');
    expect(cardWorldOptions[1].getAttribute('aria-selected')).toBe('false');
    act(() => { cardWorldOptions[1].click(); });
    await flush();
    expect(apiMocks.setWorldbookBinding).toHaveBeenCalledWith('card-1', { primary: '主书', additional: ['附书'] });

    // 3. WorldbookLibrary bindings tab
    apiMocks.readWorldbook.mockResolvedValue({ name: '附书', entries: [], updatedAt: 1 });
    apiMocks.worldbookUsage.mockResolvedValue({
      name: '附书',
      cards: [
        { cardId: 'card-1', cardName: '艾拉', primaryName: '主书', primary: false, additional: false, chats: [] },
      ],
    });
    act(() => {
      root.render(
        <ConfirmProvider>
          <WorldbookLibrary open={true} onClose={() => undefined} notify={() => undefined} />
        </ConfirmProvider>,
      );
    });
    await flush();

    const bookBtn = container.querySelectorAll('.worldbook-book').find((b: any) => b.textContent.includes('附书'));
    act(() => { bookBtn.click(); });
    await flush();

    const bindingsTab = container.querySelectorAll('.worldbook-subbar [role="radio"]').find((b: any) => b.textContent.includes('绑定关系'));
    act(() => { bindingsTab.click(); });
    await flush();

    expect(container.querySelectorAll('input[type="checkbox"]')).toHaveLength(0);
    const libListbox = container.querySelector('.worldbook-bindings [role="listbox"]');
    expect(libListbox.getAttribute('aria-multiselectable')).toBe('true');
    const libOption = libListbox.querySelector('[role="option"]');
    act(() => { libOption.click(); });
    await flush();
    expect(apiMocks.setWorldbookBinding).toHaveBeenCalledWith('card-1', { primary: '主书', additional: ['附书'] });

    act(() => { root.unmount(); });
  });
});
