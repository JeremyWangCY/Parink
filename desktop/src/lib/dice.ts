import type { DiceCheck } from '../types';

/// COC 难度档位：与后端 `extras.rs normalize_difficulty` 认的词一致。
export const COC_DIFFICULTIES = [
  { value: 'normal', label: '普通' },
  { value: 'hard', label: '困难' },
  { value: 'extreme', label: '极难' },
] as const;

export type CocDifficulty = (typeof COC_DIFFICULTIES)[number]['value'];

/// 难度归一化：认中文与英文别名，认不出按普通。
export function normalizeDifficulty(value: string): CocDifficulty {
  const v = value.trim().toLowerCase();
  if (v === 'hard' || v === '困难') return 'hard';
  if (v === 'extreme' || v === '极限' || v === '极难') return 'extreme';
  return 'normal';
}

/// 难度值 → 中文标签（下拉与结果卡共用）。
export function difficultyLabel(value: string): string {
  const normalized = normalizeDifficulty(value);
  return COC_DIFFICULTIES.find((item) => item.value === normalized)?.label ?? '普通';
}

/// 结果卡主文案：优先 COC 档位（tier + grade），缺省退回旧的成功/失败。
export function checkHeadline(check: DiceCheck): string {
  if (check.tier) {
    return check.grade ? `${check.tier} · ${check.grade}` : check.tier;
  }
  return check.success ? '成功' : '失败';
}

/// 结果卡副文案：优先后端返回的完整 `text`，空则退回旧的差值/目标值展示。
export function checkDetail(check: DiceCheck): string {
  if (check.text && check.text.trim()) return check.text.trim();
  const margin = check.margin >= 0 ? `+${check.margin}` : `${check.margin}`;
  const target = check.target ?? check.dc;
  return `差值 ${margin} · 目标 ${target}`;
}
