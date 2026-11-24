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

function installMiniDom() {
  const docListeners = new Map<string, Set<EventListener>>();
  const winListeners = new Map<string, Map<boolean, Set<EventListener>>>();

  const matchesSingle = (node: any, token: string): boolean => {
    if (!node || node.nodeType !== 1) return false;
    let rest = token;
    const tagMatch = rest.match(/^[a-zA-Z0-9_-]+/);
    if (tagMatch) {
      if (node.tagName !== tagMatch[0].toUpperCase()) return false;
      rest = rest.slice(tagMatch[0].length);
    }
    while (rest.length > 0) {
      if (rest.startsWith('.')) {
        const m = rest.match(/^\.([a-zA-Z0-9_-]+)/);
        if (!m) return false;
        const classes = (node.getAttribute?.('class') ?? '').split(/\s+/).filter(Boolean);
        if (!classes.includes(m[1])) return false;
        rest = rest.slice(m[0].length);
      } else if (rest.startsWith('[')) {
        const m = rest.match(/^\[([a-zA-Z0-9_-]+)="([^"]*)"\]/);
        if (!m) return false;
        if (node.getAttribute?.(m[1]) !== m[2]) return false;
        rest = rest.slice(m[0].length);
      } else if (rest.startsWith('#')) {
        const m = rest.match(/^#([a-zA-Z0-9_-]+)/);
        if (!m) return false;
        if (node.getAttribute?.('id') !== m[1]) return false;
        rest = rest.slice(m[0].length);
      } else {
        return false;
      }
    }
    return true;
  };

  class MiniNode {
    get value(): string { return (this as any).__value ?? ''; }
    set value(v: string) { (this as any).__value = String(v); }
  }

  const createNode = (tagName: string): any => {
    const children: any[] = [];
    const attrs = new Map<string, string>();
    const elListeners = new Map<string, Set<(ev: any) => void>>();
    const el: any = {
      nodeType: 1,
      tagName: tagName.toUpperCase(),
      nodeName: tagName.toUpperCase(),
      children,
      childNodes: children,
      parentNode: null,
      style: {},
      ownerDocument: null as any,
      __value: '',
      get type() { return attrs.get('type') ?? (tagName.toLowerCase() === 'textarea' ? 'textarea' : 'text'); },
      set type(v: string) { attrs.set('type', String(v)); },
      get id() { return attrs.get('id') ?? ''; },
      set id(v: string) { attrs.set('id', String(v)); },
      get className() { return attrs.get('class') ?? ''; },
      set className(v: string) { attrs.set('class', String(v)); },
      get disabled() { return attrs.has('disabled'); },
      set disabled(v: boolean) {
        if (v) attrs.set('disabled', '');
        else attrs.delete('disabled');
      },
      get textContent(): string {
        return children.map((c) => (c.nodeType === 3 ? c.nodeValue : c.textContent) ?? '').join('');
      },
      set textContent(v: string) {
        children.length = 0;
        if (v) children.push(doc.createTextNode(String(v)));
      },
      get firstChild() { return children[0] ?? null; },
      get lastChild() { return children[children.length - 1] ?? null; },
      get nextSibling() {
        if (!this.parentNode) return null;
        const idx = this.parentNode.children.indexOf(this);
        return idx >= 0 ? this.parentNode.children[idx + 1] ?? null : null;
      },
      setAttribute(name: string, value: string) { attrs.set(name, String(value)); },
      getAttribute(name: string) { return attrs.get(name) ?? null; },
      removeAttribute(name: string) { attrs.delete(name); },
      hasAttribute(name: string) { return attrs.has(name); },
      appendChild(child: any) {
        child.parentNode = this;
        children.push(child);
        return child;
      },
      insertBefore(child: any, ref: any) {
        child.parentNode = this;
        const idx = ref ? children.indexOf(ref) : -1;
        if (idx >= 0) children.splice(idx, 0, child);
        else children.push(child);
        return child;
      },
      removeChild(child: any) {
        const idx = children.indexOf(child);
        if (idx >= 0) children.splice(idx, 1);
        child.parentNode = null;
        return child;
      },
      contains(target: any): boolean {
        if (!target) return false;
        if (target === this) return true;
        return children.some((c) => c.contains?.(target));
      },
      addEventListener(type: string, fn: any) {
        if (!elListeners.has(type)) elListeners.set(type, new Set());
        elListeners.get(type)!.add(fn);
      },
      removeEventListener(type: string, fn: any) {
        elListeners.get(type)?.delete(fn);
      },
      attachEvent() {},
      detachEvent() {},
      dispatchEvent(ev: any) {
        ev.target = ev.target ?? this;
        ev.currentTarget = this;
        ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true; });
        ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true; });
        ev.composedPath = () => {
          const path: any[] = [];
          let cur: any = this;
          while (cur) { path.push(cur); cur = cur.parentNode; }
          path.push(doc, win);
          return path;
        };
        let cur: any = this;
        while (cur && !ev.cancelBubble) {
          ev.currentTarget = cur;
          cur.__listeners?.get(ev.type)?.forEach((fn: any) => fn(ev));
          cur = cur.parentNode;
        }
        return !ev.defaultPrevented;
      },
      __listeners: elListeners,
      focus() { doc.activeElement = this; },
      scrollIntoView() {},
      scrollTo() {},
      getBoundingClientRect() {
        return { left: 100, right: 260, top: 100, bottom: 136, width: 160, height: 36 };
      },
      click() {
        if (this.disabled) return;
        this.dispatchEvent({ type: 'click', bubbles: true });
      },
      querySelectorAll(sel: string): any[] {
        const parts = sel.trim().split(/\s+/);
        const search = (root: any, partIdx: number): any[] => {
          const token = parts[partIdx];
          const found: any[] = [];
          for (const c of root.children ?? []) {
            if (matchesSingle(c, token)) {
              if (partIdx === parts.length - 1) found.push(c);
              else found.push(...search(c, partIdx + 1));
            }
            found.push(...search(c, partIdx));
          }
          return [...new Set(found)];
        };
        return search(this, 0);
      },
      querySelector(sel: string): any {
        return this.querySelectorAll(sel)[0] ?? null;
      },
    };
    Object.setPrototypeOf(el, MiniNode.prototype);
    return el;
  };
  const doc: any = {
    nodeType: 9,
    activeElement: null,
    defaultView: null as any,
    body: null as any,
    documentElement: null as any,
    createElement(tag: string) {
      const n = createNode(tag);
      n.ownerDocument = doc;
      return n;
    },
    createElementNS(_ns: string, tag: string) {
      return doc.createElement(tag);
    },
    createTextNode(text: string) {
      return { nodeType: 3, nodeValue: text, textContent: text, ownerDocument: doc, parentNode: null };
    },
    createComment() {
      return { nodeType: 8, ownerDocument: doc, parentNode: null };
    },
    addEventListener(type: string, fn: EventListener) {
      if (!docListeners.has(type)) docListeners.set(type, new Set());
      docListeners.get(type)!.add(fn);
    },
    removeEventListener(type: string, fn: EventListener) {
      docListeners.get(type)?.delete(fn);
    },
    querySelector(sel: string) { return body.querySelector(sel); },
    querySelectorAll(sel: string) { return body.querySelectorAll(sel); },
  };
  const body = doc.createElement('body');
  doc.body = body;
  doc.documentElement = doc.createElement('html');
  doc.documentElement.appendChild(body);
  const win: any = {
    document: doc,
    innerWidth: 1280,
    innerHeight: 800,
    HTMLIFrameElement: function HTMLIFrameElement() {},
    addEventListener(type: string, fn: EventListener, capture = false) {
      if (!winListeners.has(type)) winListeners.set(type, new Map([[false, new Set()], [true, new Set()]]));
      winListeners.get(type)!.get(Boolean(capture))!.add(fn);
    },
    removeEventListener(type: string, fn: EventListener, capture = false) {
      winListeners.get(type)?.get(Boolean(capture))?.delete(fn);
    },
    dispatchEvent(ev: any) {
      ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true; });
      ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true; });
      const byCapture = winListeners.get(ev.type);
      byCapture?.get(true)?.forEach((fn) => fn(ev));
      if (!ev.cancelBubble) byCapture?.get(false)?.forEach((fn) => fn(ev));
    },
    matchMedia: () => ({ matches: false, addEventListener: () => {}, removeEventListener: () => {} }),
  };
  doc.defaultView = win;
  (globalThis as any).window = win;
  (globalThis as any).document = doc;
  (globalThis as any).HTMLElement = function HTMLElement() {};
  (globalThis as any).HTMLInputElement = function HTMLInputElement() {};
  (globalThis as any).HTMLTextAreaElement = function HTMLTextAreaElement() {};
  (globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
  return { doc, body };
}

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

    expect(container.textContent).toContain('逐表更新频率覆盖');
    const recapFreqInput = container.querySelectorAll('input').find((el: any) => el.getAttribute('aria-label') === '纪要表 频率覆盖');
    const actorFreqInput = container.querySelectorAll('input').find((el: any) => el.getAttribute('aria-label') === '角色表 频率覆盖');
    expect(recapFreqInput.value).toBe('2');
    expect(actorFreqInput.value).toBe('');

    setControlValue(actorFreqInput, '4');
    await flush();

    const saveBtn = container.querySelectorAll('.card-studio-main button').find((b: any) => b.textContent.includes('保存卡级设置'));
    act(() => { saveBtn.click(); });
    await flush();

    expect(apiMocks.cardSettingsSave).toHaveBeenCalledWith('card-1', expect.objectContaining({
      frequencies: { '纪要表': 2, '角色表': 4 },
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
