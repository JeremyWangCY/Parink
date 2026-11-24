import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const apiMocks = vi.hoisted(() => ({
  acuDiceState: vi.fn(),
  acuDiceCall: vi.fn(),
  diceLog: vi.fn(async () => []),
  diceStats: vi.fn(async () => []),
  diceCheck: vi.fn(),
  diceOpposed: vi.fn(),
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
  listWritingSkills: vi.fn(),
  listImageStyles: vi.fn(),
  settingsBundle: vi.fn(),
  settings: vi.fn(async () => ({ show_dice_outcome: 'true' })),
  webSearchConfig: vi.fn(async () => ({ enabled: false })),
  renderFloors: vi.fn(async () => ({})),
}));

vi.mock('../lib/api', () => ({
  api: apiMocks,
}));

vi.mock('@tauri-apps/plugin-dialog', () => ({
  open: vi.fn(async () => null),
  save: vi.fn(async () => null),
}));

import { CardStudio } from './CardStudio';
import { ConfirmProvider } from './ConfirmDialog';
import { DicePanel } from './DicePanel';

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
      style: { setProperty() {}, removeProperty() {} },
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
      attachEvent() {},
      detachEvent() {},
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
    oninput: null,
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
    getElementById(id: string) { return body.querySelector(`#${id}`); },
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
    dispatchEvent(event: Event) {
      const buckets = winListeners.get(event.type);
      if (buckets) {
        for (const set of buckets.values()) {
          for (const fn of set) fn(event);
        }
      }
      return true;
    },
    matchMedia: () => ({ matches: false, addEventListener() {}, removeEventListener() {} }),
    getComputedStyle: () => ({}),
  };
  doc.defaultView = win;
  (globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
  (globalThis as any).window = win;
  (globalThis as any).document = doc;
  (globalThis as any).HTMLElement = function HTMLElement() {};
  (globalThis as any).HTMLInputElement = function HTMLInputElement() {};
  (globalThis as any).HTMLTextAreaElement = function HTMLTextAreaElement() {};
  (globalThis as any).HTMLIFrameElement = win.HTMLIFrameElement;
  (globalThis as any).CSS = { escape: (s: string) => s };
  (globalThis as any).requestAnimationFrame = (cb: () => void) => { cb(); return 0; };
  const NodeCtor: any = function Node() {};
  NodeCtor.ELEMENT_NODE = 1;
  NodeCtor.TEXT_NODE = 3;
  (globalThis as any).Node = NodeCtor;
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

const flush = async () => {
  for (let i = 0; i < 6; i++) {
    await act(async () => { await Promise.resolve(); });
  }
};

describe('Wave 3 parity UI surfaces', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('DicePanel supports AcuDice formula roll, attribute check, suggestion command, and action fill', async () => {
    const { body } = installMiniDom();
    const container = body.ownerDocument.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onFillDraft = vi.fn();

    apiMocks.acuDiceState.mockResolvedValue({
      roster: ['艾拉'],
      attributesByCharacter: { 艾拉: { 侦查: 75 } },
      sourcesByCharacter: { 艾拉: { 侦查: '记录表' } },
      tableNames: ['主角信息表'],
      describe: '主角信息表（主角表）',
      hasTables: true,
      hasMvu: false,
      suggestions: [
        { label: '观察门锁', command: '检定 艾拉 侦查 难度=困难', caption: '检定 艾拉 侦查 难度=困难', fixed: null, unknownDifficulty: null, error: null },
      ],
      options: ['推开木门'],
      tableChips: ['观察门锁', '推开木门'],
      history: [],
      pendingCount: 2,
    });
    apiMocks.acuDiceCall.mockImplementation(async (_chatId: string, method: string) => {
      if (method === 'roll') return { total: 10, breakdown: '2d6+3 = 10', rawDice: [4, 3], keptDice: [4, 3] };
      if (method === 'check') return { success: true, total: 18, target: 75, margin: 57, rating: '困难成功', message: '侦查：1d100=18 ≤ 75，困难成功', dice: { rawDice: [18], keptDice: [18] } };
      if (method === 'runCommand') return '侦查：1d100=22-20 ≤ 75，困难成功';
      return null;
    });

    act(() => {
      root.render(
        <ConfirmProvider>
          <DicePanel open={true} chatId="chat-1" onClose={() => undefined} notify={() => undefined} onFillDraft={onFillDraft} />
        </ConfirmProvider>,
      );
    });
    await flush();

    expect(container.textContent).toContain('待注入下轮正文：2 条');

    // 属性检定
    const attrCheckBtn = container.querySelectorAll('button').find((b: any) => b.textContent.includes('属性检定'));
    expect(attrCheckBtn).toBeTruthy();
    act(() => { attrCheckBtn.click(); });
    await flush();
    expect(apiMocks.acuDiceCall).toHaveBeenCalledWith('chat-1', 'check', expect.objectContaining({ name: '艾拉', attribute: '侦查' }));

    // 自由掷骰
    const rollTab = container.querySelectorAll('.dice-tabs button').find((b: any) => b.textContent.includes('自由掷骰'));
    act(() => { rollTab.click(); });
    await flush();
    const formulaBtn = container.querySelectorAll('.dice-controls button.primary').find((b: any) => b.textContent.includes('掷骰'));
    act(() => { formulaBtn.click(); });
    await flush();
    expect(apiMocks.acuDiceCall).toHaveBeenCalledWith('chat-1', 'roll', { formula: '2d6+3' });
    expect(container.textContent).toContain('2d6+3 = 10');

    // 建议与选项
    const suggestTab = container.querySelectorAll('.dice-tabs button').find((b: any) => b.textContent.includes('建议与选项'));
    act(() => { suggestTab.click(); });
    await flush();
    const execBtn = container.querySelectorAll('button').find((b: any) => b.textContent === '执行');
    act(() => { execBtn.click(); });
    await flush();
    expect(apiMocks.acuDiceCall).toHaveBeenCalledWith('chat-1', 'runCommand', { command: '检定 艾拉 侦查 难度=困难' });

    const optionBtn = container.querySelectorAll('.dice-quick button').find((b: any) => b.textContent === '推开木门');
    act(() => { optionBtn.click(); });
    expect(onFillDraft).toHaveBeenCalledWith('推开木门');

    act(() => { root.unmount(); });
  });

  it('CardStudio exposes profile toggle, appearances, image overrides, and per-stage MultiSelect skills without native checkboxes', async () => {
    const { body } = installMiniDom();
    const container = body.ownerDocument.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    apiMocks.readCard.mockResolvedValue({
      id: 'card-1', name: '艾拉', spec: 'chara_card_v2', description: '', personality: '',
      scenario: '', firstMes: '你好', mesExample: '', systemPrompt: '', postHistoryInstructions: '',
      creatorNotes: '', creator: '', characterVersion: '', tags: [], alternateGreetings: [],
      book: null, extensions: {}, raw: {},
    });
    apiMocks.cardSettingsGet.mockResolvedValue({
      window: 20, wordsMin: 300, wordsMax: 900, person: null, checks: true, summaryEvery: 5,
      frequencies: {}, autoIllustrate: false, profile: true, imageProfile: null, imageStyle: null,
      imageBudget: 0, imageSeed: false, appearances: {},
      stageSkills: { plan: null, write: null, update: null, review: null, image: null },
      stageModels: { plan: null, write: null, update: null, review: null, image: null },
    });
    apiMocks.cardSettingsSave.mockImplementation(async (_id: string, next: any) => {
      apiMocks.cardSettingsGet.mockResolvedValue(next);
      return { id: 'card-1', name: '艾拉', creator: '', tags: [], hasCover: false, sourceSha256: '', cardSha256: '', importedAt: 1, updatedAt: 2 };
    });
    apiMocks.listWritingSkills.mockResolvedValue({
      catalog: [
        { name: '文风·克制', description: '克制', body: '正文', builtin: true, stage: 'write' },
        { name: '收尾留钩', description: '留钩', body: '留钩', builtin: true, stage: 'write' },
      ],
      enabled: ['文风·克制'],
    });
    apiMocks.listImageStyles.mockResolvedValue([]);
    apiMocks.settingsBundle.mockResolvedValue({
      image_services: JSON.stringify([{ id: 'nai-1', name: 'NovelAI 主力', model: 'nai-diffusion-4-5-full' }]),
    });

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

    expect(container.querySelectorAll('input[type="checkbox"]')).toHaveLength(0);
    expect(container.querySelectorAll('select')).toHaveLength(0);

    // Toggle 工作台改造版 (Switch role="switch")
    const profileSwitch = container.querySelectorAll('button').find((b: any) => b.getAttribute('aria-label') === '工作台改造版');
    expect(profileSwitch).toBeTruthy();
    act(() => { profileSwitch.click(); });

    // Toggle 固定角色种子
    const seedSwitch = container.querySelectorAll('button').find((b: any) => b.getAttribute('aria-label') === '固定角色种子');
    expect(seedSwitch).toBeTruthy();
    act(() => { seedSwitch.click(); });

    // 添加角色外貌
    const addLookBtn = container.querySelectorAll('button').find((b: any) => b.textContent.includes('添加人物'));
    act(() => { addLookBtn.click(); });
    await flush();
    const nameInput = container.querySelectorAll('input').find((el: any) => el.getAttribute('aria-label') === '外貌角色名 1');
    const lookInput = container.querySelectorAll('input').find((el: any) => el.getAttribute('aria-label') === '外貌提示词 1');
    setControlValue(nameInput, '林澈');
    setControlValue(lookInput, 'boy, black hair');

    // 选择正文阶段写作 Skill MultiSelect
    const writeSkillBox = container.querySelectorAll('[role="listbox"]').find((el: any) => el.getAttribute('aria-label') === '正文阶段写作 Skill');
    expect(writeSkillBox).toBeTruthy();
    const hookOpt = writeSkillBox.querySelectorAll('[role="option"]').find((el: any) => el.textContent.includes('收尾留钩'));
    act(() => { hookOpt.click(); });
    await flush();

    const saveBtn = container.querySelectorAll('.card-studio-main button').find((b: any) => b.textContent.includes('保存卡级设置'));
    act(() => { saveBtn.click(); });
    await flush();

    expect(apiMocks.cardSettingsSave).toHaveBeenCalledWith(
      'card-1',
      expect.objectContaining({
        profile: false,
        imageSeed: true,
        appearances: { 林澈: 'boy, black hair' },
        stageSkills: expect.objectContaining({
          write: ['文风·克制', '收尾留钩'],
        }),
      }),
    );

    act(() => { root.unmount(); });
  });

  it('3. ChatView COC 选项检定：填入选项正文、下方小字显示结果、再点重掷、设置可开关显示且发送附带结果', async () => {
    const { ChatView } = await import('./ChatView');
    const { ConfirmProvider } = await import('./ConfirmDialog');
    apiMocks.settingsBundle.mockResolvedValue({ show_dice_outcome: 'true' });
    apiMocks.acuDiceState.mockResolvedValue({
      characters: [],
      suggestions: [
        { label: '翻越矮墙窥探', command: '检定 敏捷 难度=困难', caption: '敏捷 · 困难', fixed: '' },
        { label: '直接推门落座', command: '无', caption: '无', fixed: '无' },
      ],
      results: [],
    });
    apiMocks.acuDiceCall
      .mockResolvedValueOnce('【COC检定】敏捷（困难，目标≤34）：1d100=28 → 困难成功')
      .mockResolvedValueOnce('【COC检定】敏捷（困难，目标≤34）：1d100=12 → 极难成功');

    const onSend = vi.fn().mockResolvedValue(undefined);
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);

    act(() => {
      root.render(
        <ConfirmProvider>
        <ChatView
          {...({
            card: { name: '林雾', description: '', personality: '', scenario: '', firstMes: '', systemPrompt: '', alternateGreetings: [], tags: [], creator: 'tester', version: '1', book: null, regex: [], raw: {} },
            chat: { id: 'chat-1', cardId: 'card-1', title: '雨夜茶馆', updatedAt: 1 },
            messages: [{ id: 1, chatId: 'chat-1', seq: 1, role: 'assistant', content: '雨声拍打着木窗。', createdAt: 1, variables: null, swipes: null, swipeId: 0 }],
            memoryOptions: [],
            illustrations: [],
            generation: null,
            profileId: 'prof-1',
            busy: false,
            reading: { fontSize: 16, lineHeight: 1.7, serif: true },
            galleryOpen: false,
            onGalleryClose: () => undefined,
            onSend,
            onStop: async () => undefined,
            onRegenerate: async () => undefined,
            onSwitchSwipe: async () => undefined,
            onEditMessage: async () => undefined,
            onDeleteAfter: async () => undefined,
            onFork: async () => undefined,
            onIllustrate: async () => undefined,
            onSelectIllustration: async () => undefined,
            onRerollIllustration: async () => undefined,
            onDeleteIllustration: async () => undefined,
            onSpeak: async () => '',
            onSearch: async () => [],
            searchOpen: false,
            onSearchClose: () => undefined,
            onLoadOlder: async () => undefined,
            onLoadOlderUpTo: async () => undefined,
            onOpenSettings: () => undefined,
            onPluginDraftConsumed: () => undefined,
            notify: () => undefined,
          } as any)}
        />
        </ConfirmProvider>,
      );
    });
    await flush();

    const optBtn = Array.from(container.querySelectorAll('button')).find((b: any) => b.textContent.includes('翻越矮墙窥探')) as any;
    expect(optBtn).toBeTruthy();

    act(() => { optBtn.click(); });
    await flush();

    const textarea = container.querySelectorAll('textarea')[0];
    expect(textarea.value).toBe('翻越矮墙窥探');
    expect(textarea.value).not.toContain('1d100');
    const diceNote1 = container.querySelectorAll('.composer-dice-note')[0];
    expect(diceNote1?.textContent).toContain('1d100=28 → 困难成功');

    // 再点同一选项即重掷
    act(() => { optBtn.click(); });
    await flush();
    expect(apiMocks.acuDiceCall).toHaveBeenCalledTimes(2);
    const diceNote2 = container.querySelectorAll('.composer-dice-note')[0];
    expect(diceNote2?.textContent).toContain('1d100=12 → 极难成功');

    // 关闭「显示掷骰结果」开关：隐藏小字，但发送仍附带结果
    act(() => {
      window.dispatchEvent(new CustomEvent('gorp:setting-changed', { detail: { key: 'show_dice_outcome', value: 'false' } }));
    });
    await flush();
    expect(container.querySelectorAll('.composer-dice-note').length).toBe(0);

    const sendBtn = Array.from(container.querySelectorAll('button')).find((b: any) => b.getAttribute('class')?.includes('send-button')) as any;
    act(() => { sendBtn.click(); });
    await flush();

    expect(onSend).toHaveBeenCalledWith('翻越矮墙窥探\n\n【COC检定】敏捷（困难，目标≤34）：1d100=12 → 极难成功');
    act(() => { root.unmount(); });
  });
});
