import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const apiMocks = vi.hoisted(() => ({
  getMemory: vi.fn(),
  saveMemorySummary: vi.fn(),
  deleteMemorySummary: vi.fn(),
  listProfiles: vi.fn(),
  listSheets: vi.fn(),
  sheetDetail: vi.fn(),
  updateSheetExport: vi.fn(),
  updateSheetFrequency: vi.fn(),
  getTableData: vi.fn(),
  saveTableData: vi.fn(),
  settingsBundle: vi.fn(),
  settingSet: vi.fn(),
  listPresets: vi.fn(),
  presetDetail: vi.fn(),
  listStyles: vi.fn(),
  listPlugins: vi.fn(),
  listImageStyles: vi.fn(),
  readCard: vi.fn(),
  cardSettingsGet: vi.fn(),
  cardSettingsSave: vi.fn(),
  cardCover: vi.fn(),
  getWorldbookBinding: vi.fn(),
  listWorldbooks: vi.fn(),
  workbenchProfile: vi.fn(),
  workbenchInventory: vi.fn(),
  workbenchSave: vi.fn(),
  webSearchConfig: vi.fn(),
  readPlugin: vi.fn(),
  listAllIllustrations: vi.fn(),
  listGallery: vi.fn(),
  usageStats: vi.fn(),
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
import { Inspector } from './Inspector';
import { SettingsCenter } from './SettingsCenter';
import { CardStudio } from './CardStudio';
import { Workbench } from './Workbench';
import { installMiniDom } from '../test/setupDom';


function setControlValue(el: any, nextValue: string) {
  const protoDesc = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el), 'value');
  act(() => {
    el.dispatchEvent({ type: 'focusin', bubbles: true, target: el });
    if (protoDesc?.set) protoDesc.set.call(el, nextValue);
    else el.value = nextValue;
    el.dispatchEvent({ type: 'input', bubbles: true, target: el });
    el.dispatchEvent({ type: 'keyup', bubbles: true, target: el });
    el.dispatchEvent({ type: 'change', bubbles: true, target: el });
    el.dispatchEvent({ type: 'focusout', bubbles: true, target: el });
  });
}

async function flush() {
  for (let i = 0; i < 6; i++) {
    await act(async () => {
      await Promise.resolve();
    });
  }
}

describe('#18 前端清理与填表周期入口回归', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    apiMocks.listProfiles.mockResolvedValue([
      { id: 'p1', name: '主力', kind: 'openai', endpoint: 'https://x', model: 'gpt-4o-mini', temperature: 0.7, maxTokens: 1024, updatedAt: 1 },
    ]);
    apiMocks.settingsBundle.mockResolvedValue({ memory_enabled: 'true', table_enabled: 'true', memory_every: '8' });
    apiMocks.settingSet.mockResolvedValue(undefined);
    apiMocks.listPresets.mockResolvedValue([]);
    apiMocks.listStyles.mockResolvedValue([]);
    apiMocks.listPlugins.mockResolvedValue([]);
    apiMocks.listImageStyles.mockResolvedValue([]);
    apiMocks.webSearchConfig.mockResolvedValue({ enabled: false, endpoint: '', maxResults: 8, region: 'zh-CN', timeoutSecs: 20, keyPresent: false });
    apiMocks.listAllIllustrations.mockResolvedValue([]);
    apiMocks.listGallery.mockResolvedValue([]);
    apiMocks.usageStats.mockResolvedValue({ rounds: [], totals: { inputTokens: 0, cachedTokens: 0, outputTokens: 0, calls: 0, millis: 0, toolCalls: 0 } });
  });

  afterEach(() => {
    delete (globalThis as any).window;
    delete (globalThis as any).document;
  });

  it('Inspector 已移除记忆页，长期记忆统一由记录表纪要表承担', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    apiMocks.getMemory.mockResolvedValue({
      summaries: [{ from: 1, to: 3, text: '初到酒馆' }],
      tables: [],
      options: null,
      script: [],
    });

    act(() => {
      root.render(
        <Inspector
          chat={{ id: 'c1', cardId: 'card1', title: '测试', openingId: 'primary', createdAt: 1, updatedAt: 1, preview: null, floors: 3 }}
          card={null}
          messages={[{ id: 10, chatId: 'c1', seq: 3, role: 'assistant', content: 'hi', createdAt: 1, variables: null, swipes: null, swipeId: 0 }]}
          generation={null}
          onSaveVariables={async () => undefined}
          onOpenCardStudio={() => undefined}
          onOpenWorldbooks={() => undefined}
        />,
      );
    });
    await flush();

    const tabs = [...container.querySelectorAll('.inspector-tabs button')].map((b: any) => b.textContent ?? '');
    expect(tabs.some((t) => t.includes('记忆'))).toBe(false);
    expect(tabs.some((t) => t.includes('状态'))).toBe(true);
    expect(tabs.some((t) => t.includes('表格'))).toBe(true);
    expect(container.textContent).not.toContain('长期记忆');
    expect(apiMocks.saveMemorySummary).not.toHaveBeenCalled();

    act(() => { root.unmount(); });
  });

  it('表格默认只读，点击卡片进入编辑，保存前二次确认', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    const sheet = {
      name: '主角信息', ddl: '', note: '', examples: '', periodic: false, keyed: false, index: [], export: null,
      schema: {
        table: 'actors', label: '主角信息', maxRows: 1,
        columns: [
          { name: 'row_id', label: '行号', notNull: true, unique: false, integer: true },
          { name: '姓名', label: '姓名', notNull: false, unique: false, integer: false },
        ],
      },
    };
    apiMocks.listSheets.mockResolvedValue([{ name: '默认表格', active: true, sheets: 1, labels: ['主角信息'], updatedAt: 1 }]);
    apiMocks.sheetDetail.mockResolvedValue([sheet]);
    apiMocks.getTableData.mockResolvedValue({ actors: [{ row_id: '1', 姓名: '沈砚' }] });
    apiMocks.saveTableData.mockResolvedValue({ summaries: [], tables: [], options: null, script: [] });

    act(() => {
      root.render(
        <ConfirmProvider>
          <Inspector
            chat={{ id: 'c1', cardId: 'card1', title: '测试', openingId: 'primary', createdAt: 1, updatedAt: 1, preview: null, floors: 3 }}
            card={null}
            messages={[]}
            generation={null}
            onSaveVariables={async () => undefined}
            onOpenCardStudio={() => undefined}
            onOpenWorldbooks={() => undefined}
          />
        </ConfirmProvider>,
      );
    });
    await flush();

    const tableTab = container.querySelectorAll('.inspector-tabs button').find((b: any) => b.textContent.includes('表格'));
    act(() => { tableTab.click(); });
    await flush();
    await flush();

    expect(container.querySelectorAll('.sheet-row-card input').length).toBe(0);
    expect(container.textContent).toContain('沈砚');

    act(() => { (container.querySelector('.sheet-row-card') as any).click(); });
    await flush();
    expect(container.querySelectorAll('.sheet-row-card.is-editing input').length).toBeGreaterThan(0);

    const saveBtn = container.querySelectorAll('.sheet-edit-bar button').find((b: any) => b.textContent.includes('保存修改'));
    act(() => { saveBtn.click(); });
    await flush();
    expect(body.textContent).toContain('确认把这张表的改动写入当前对话');
    expect(apiMocks.saveTableData).not.toHaveBeenCalled();

    const confirmBtn = [...body.querySelectorAll('button')].find((b: any) => b.textContent === '确认保存');
    act(() => { confirmBtn.click(); });
    await flush();
    await flush();
    expect(apiMocks.saveTableData).toHaveBeenCalled();

    act(() => { root.unmount(); });
  });

  it('SettingsCenter 通用设置移除孤立 memory_every，表格页展示并编辑单表更新频率', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    const initialSheets = [
      {
        name: '纪要表',
        ddl: 'CREATE TABLE chronicle (row_id INTEGER PRIMARY KEY, summary TEXT);',
        note: '定期写纪要',
        examples: '',
        periodic: true,
        frequency: 5,
        keyed: false,
        index: [],
        export: null,
        schema: { table: 'chronicle', label: '纪要表', columns: [{ name: 'row_id', label: '行号', notNull: true, unique: false, integer: true }], maxRows: null },
      },
    ];
    apiMocks.listSheets.mockResolvedValue([{ name: '默认表格', active: true, sheets: 1, labels: ['纪要表'], updatedAt: 1 }]);
    apiMocks.sheetDetail.mockResolvedValue(initialSheets);
    apiMocks.updateSheetFrequency.mockResolvedValue([{ ...initialSheets[0], frequency: 3, periodic: true }]);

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

    const generalTab = container.querySelectorAll('.settings-rail nav button').find((b: any) => b.textContent.includes('通用'));
    act(() => { generalTab.click(); });
    await flush();

    expect(container.textContent).not.toContain('自动纪要间隔');
    expect(container.textContent).toContain('记录表');
    expect(container.textContent).not.toContain('长期记忆');
    expect(container.textContent).toContain('记录表');

    const sheetsTab = container.querySelectorAll('.settings-rail nav button').find((b: any) => b.textContent.includes('表格'));
    act(() => { sheetsTab.click(); });
    await flush();

    // 默认不直接展开默认表格内容，点击模板后才展示子表
    expect(container.textContent).not.toContain('每 5 层');
    const templateRow = container.querySelector('.sheet-template-main');
    act(() => { templateRow.click(); });
    await flush();

    expect(container.textContent).toContain('每 5 层');
    const freqInput = container.querySelectorAll('input').find((el: any) => el.getAttribute('aria-label') === '纪要表 更新频率');
    expect(freqInput).toBeTruthy();
    expect(freqInput.value).toBe('5');

    setControlValue(freqInput, '3');
    await flush();

    expect(apiMocks.updateSheetFrequency).toHaveBeenCalledWith('默认表格', '纪要表', 3);

    act(() => { root.unmount(); });
  });

  it('CardStudio 支持查看与保存卡级逐表更新频率覆盖（frequencies）', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    apiMocks.readCard.mockResolvedValue({
      id: 'card-1', name: '艾拉', spec: 'chara_card_v2', description: '', personality: '',
      scenario: '', firstMes: '你好', mesExample: '', systemPrompt: '', postHistoryInstructions: '',
      creatorNotes: '', creator: '', characterVersion: '', tags: [], alternateGreetings: [],
      book: null, extensions: {}, raw: {},
    });
    const savedSettings = {
      window: 20, wordsMin: 300, wordsMax: 900, person: null, checks: true, summaryEvery: 5,
      frequencies: { '纪要表': 2 }, autoIllustrate: false,
      stageModels: { plan: null, write: null, update: null, review: null, image: null },
    };
    apiMocks.cardSettingsGet.mockResolvedValue(savedSettings);
    apiMocks.cardSettingsSave.mockImplementation(async (_id: string, next: any) => {
      apiMocks.cardSettingsGet.mockResolvedValue(next);
      return { id: 'card-1', name: '艾拉', creator: '', tags: [], hasCover: false, sourceSha256: '', cardSha256: '', importedAt: 1, updatedAt: 2 };
    });
    apiMocks.workbenchProfile.mockResolvedValue({
      analysis: '', contract: {}, guidance: { plan: '', write: '', update: '', summary: '' },
      sheets: [
        { name: '纪要表', ddl: '', note: '', examples: '', periodic: true, frequency: 5, keyed: false, index: [], export: null, schema: null },
        { name: '角色表', ddl: '', note: '', examples: '', periodic: false, frequency: 0, keyed: false, index: [], export: null, schema: null },
      ],
      regex: [], book: [], openings: {}, review: [], model: '', updatedAt: 0, customs: [], acceptAdded: [], acceptRejected: [], stepStatuses: [],
    });
    apiMocks.cardCover.mockResolvedValue(null);
    apiMocks.getWorldbookBinding.mockResolvedValue({ primary: null, additional: [] });
    apiMocks.listWorldbooks.mockResolvedValue([]);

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

    const settingsNav = container.querySelectorAll('.card-studio-rail nav button').find((b: any) => b.textContent.includes('卡级设置'));
    act(() => { settingsNav.click(); });
    await flush();

    // 逐表更新频率归口到表格设置页，CardStudio 不再重复暴露，但保存时保留已有 frequencies
    expect(container.textContent).not.toContain('逐表更新频率覆盖');

    const saveBtn = container.querySelectorAll('.card-studio-main button').find((b: any) => b.textContent.includes('保存卡级设置'));
    act(() => { saveBtn.click(); });
    await flush();

    expect(apiMocks.cardSettingsSave).toHaveBeenCalledWith('card-1', expect.objectContaining({
      frequencies: { '纪要表': 2 },
    }));

    act(() => { root.unmount(); });
  });

  it('Workbench 阶段要求不暴露「总结阶段」/ guide.summary 编辑器，并保留已有 guidance.summary 数据', async () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    const profile = {
      analysis: '分析文本',
      contract: {},
      guidance: { plan: '构思要求', write: '正文包在 <content>…</content>', update: '填表要求', summary: '保留旧字段内容' },
      sheets: null,
      regex: [],
      book: [],
      openings: {},
      review: [],
      model: 'gpt-4o-mini',
      updatedAt: 1,
      customs: [],
      acceptAdded: [],
      acceptRejected: [],
      stepStatuses: [],
    };
    apiMocks.workbenchProfile.mockResolvedValue(profile);
    apiMocks.workbenchInventory.mockResolvedValue({ kind: 'v2', facts: ['facts'], markers: [], entries: 0, openings: 1, regex: 0 });
    apiMocks.workbenchSave.mockImplementation(async (_id: string, next: any) => next);

    act(() => {
      root.render(
        <Workbench
          open={true}
          cardId="card-1"
          profiles={[{ id: 'p1', name: '主力', kind: 'openai', endpoint: 'https://x', model: 'gpt-4o-mini', temperature: 0.7, maxTokens: 1024, updatedAt: 1 }]}
          onClose={() => undefined}
          notify={() => undefined}
          onSaved={async () => undefined}
        />,
      );
    });
    await flush();

    const sheetsGuideStep = container.querySelectorAll('.workbench-steps button').find((b: any) => b.textContent.includes('记录表+阶段'));
    act(() => { sheetsGuideStep.click(); });
    await flush();

    expect(container.textContent).toContain('构思阶段');
    expect(container.textContent).toContain('正文阶段');
    expect(container.textContent).toContain('填表阶段');
    expect(container.textContent).not.toContain('总结阶段');

    const saveBtn = container.querySelectorAll('footer button').find((b: any) => b.textContent.includes('保存工作台结果'));
    act(() => { saveBtn.click(); });
    await flush();

    expect(apiMocks.workbenchSave).toHaveBeenCalledWith('card-1', expect.objectContaining({
      guidance: expect.objectContaining({ summary: '保留旧字段内容' }),
    }));

    act(() => { root.unmount(); });
  });
});
