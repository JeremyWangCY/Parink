import type { CardSettings, StageModels, WorldEntry } from '../../types';

export type CardStudioTab = 'profile' | 'world' | 'regex' | 'advanced' | 'settings';

export const DEFAULT_WINDOW = 20;
export const DEFAULT_SUMMARY_EVERY = 5;
export const DEFAULT_WORDS_MIN = 800;
export const DEFAULT_WORDS_MAX = 1200;

export const emptyEntry: WorldEntry = {
  id: null,
  comment: '',
  keys: [],
  secondaryKeys: [],
  content: '',
  enabled: true,
  constant: false,
  selective: false,
  insertionOrder: 100,
  position: 'before_char',
  raw: { extensions: { depth: 4, role: 0 } },
};

export const emptySettings: CardSettings = {
  window: null,
  wordsMin: null,
  wordsMax: null,
  person: null,
  checks: null,
  summaryEvery: null,
  frequencies: {},
  autoIllustrate: null,
  profile: null,
  imageProfile: null,
  imageStyle: null,
  imageBudget: null,
  imageSeed: null,
  appearances: {},
  stageSkills: { plan: null, write: null, update: null, review: null, image: null },
  script: null,
  scriptStep: null,
  stageModels: { plan: null, write: null, update: null, review: null, image: null },
};

export const builtinStyleNames = ['厚涂', '水彩', '写实', '像素'];

export const stageModelKeys: Array<{ key: keyof StageModels; label: string }> = [
  { key: 'plan', label: '构思' },
  { key: 'write', label: '正文' },
  { key: 'update', label: '填表' },
  { key: 'review', label: '评审' },
  { key: 'image', label: '插图' },
];

export function normalizeCardSettings(next?: Partial<CardSettings> | null): CardSettings {
  return {
    ...emptySettings,
    ...next,
    frequencies: { ...(next?.frequencies ?? {}) },
    appearances: { ...(next?.appearances ?? {}) },
    stageSkills: { ...emptySettings.stageSkills, ...(next?.stageSkills ?? {}) },
    stageModels: { ...emptySettings.stageModels, ...(next?.stageModels ?? {}) },
  };
}

function sameValue(a: unknown, b: unknown): boolean {
  return (a ?? null) === (b ?? null);
}

function sameStringList(a?: string[] | null, b?: string[] | null): boolean {
  if (a == null && b == null) return true;
  if (a == null || b == null) return false;
  return a.length === b.length && a.every((v, i) => v === b[i]);
}

function sameStringRecord(a?: Record<string, string> | null, b?: Record<string, string> | null): boolean {
  const left = a ?? {};
  const right = b ?? {};
  const keys = new Set([...Object.keys(left), ...Object.keys(right)]);
  return [...keys].every((key) => (left[key] ?? '') === (right[key] ?? ''));
}

function normalizeFrequencies(map?: Record<string, number> | null): Record<string, number> {
  const out: Record<string, number> = {};
  for (const [key, value] of Object.entries(map ?? {})) {
    if (typeof value === 'number' && Number.isFinite(value) && value > 0) {
      out[key] = Math.trunc(value);
    }
  }
  return out;
}

/** 保存后回读校验：逐字段比对，返回不一致字段的中文标签。 */
export function diffSettings(saved: CardSettings, reread: CardSettings): string[] {
  const labels: Record<string, string> = {
    window: '窗口层数',
    wordsMin: '篇幅下限',
    wordsMax: '篇幅上限',
    person: '人称',
    checks: '检定开关',
    summaryEvery: '纪要周期',
    autoIllustrate: '自动配图',
    profile: '工作台改造版',
    imageProfile: '插图服务',
    imageStyle: '插图画风',
    imageBudget: '配图预算',
    imageSeed: '固定角色种子',
  };
  const diff: string[] = [];
  for (const key of Object.keys(labels) as Array<keyof CardSettings>) {
    if (!sameValue(saved[key], reread[key])) diff.push(labels[key]);
  }
  const savedFreqs = normalizeFrequencies(saved.frequencies);
  const rereadFreqs = normalizeFrequencies(reread.frequencies);
  const freqKeys = new Set([...Object.keys(savedFreqs), ...Object.keys(rereadFreqs)]);
  if ([...freqKeys].some((key) => savedFreqs[key] !== rereadFreqs[key])) {
    diff.push('逐表频率');
  }
  if (!sameStringRecord(saved.appearances, reread.appearances)) {
    diff.push('角色外貌库');
  }
  for (const stage of stageModelKeys.map((item) => item.key)) {
    if (!sameValue(saved.stageModels?.[stage], reread.stageModels?.[stage])) diff.push(`阶段模型 · ${stage}`);
    if (!sameStringList(saved.stageSkills?.[stage], reread.stageSkills?.[stage])) diff.push(`阶段 Skill · ${stage}`);
  }
  return diff;
}
