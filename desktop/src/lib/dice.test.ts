import { describe, expect, it } from 'vitest';
import {
  checkDetail,
  checkHeadline,
  difficultyLabel,
  normalizeDifficulty,
} from './dice';
import type { DiceCheck } from '../types';

function baseCheck(overrides: Partial<DiceCheck> = {}): DiceCheck {
  return {
    expression: '1d100',
    total: 30,
    rolls: [30],
    kept: [30],
    modifier: 0,
    dc: 60,
    success: true,
    margin: 30,
    mode: 'normal',
    candidates: [],
    ...overrides,
  };
}

describe('COC 难度归一化', () => {
  it('maps hard / 困难 to hard', () => {
    expect(normalizeDifficulty('hard')).toBe('hard');
    expect(normalizeDifficulty('困难')).toBe('hard');
  });
  it('maps extreme / 极难 / 极限 to extreme', () => {
    expect(normalizeDifficulty('extreme')).toBe('extreme');
    expect(normalizeDifficulty('极难')).toBe('extreme');
    expect(normalizeDifficulty('极限')).toBe('extreme');
  });
  it('falls back to normal for unknown values', () => {
    expect(normalizeDifficulty('normal')).toBe('normal');
    expect(normalizeDifficulty('')).toBe('normal');
    expect(normalizeDifficulty('advantage')).toBe('normal');
  });
  it('resolves difficulty label', () => {
    expect(difficultyLabel('hard')).toBe('困难');
    expect(difficultyLabel('extreme')).toBe('极难');
    expect(difficultyLabel('normal')).toBe('普通');
  });
});

describe('检定结果文案回落', () => {
  it('prefers tier and grade', () => {
    const check = baseCheck({ tier: '成功', grade: '困难成功' });
    expect(checkHeadline(check)).toBe('成功 · 困难成功');
  });
  it('shows tier alone when grade is missing', () => {
    const check = baseCheck({ tier: '大成功' });
    expect(checkHeadline(check)).toBe('大成功');
  });
  it('falls back to success flag without tier', () => {
    expect(checkHeadline(baseCheck({ success: true }))).toBe('成功');
    expect(checkHeadline(baseCheck({ success: false, tier: null }))).toBe('失败');
  });
  it('prefers backend text, falls back to margin and target', () => {
    const withText = baseCheck({ text: '（检定：力量 d100=30 / 困难 ≤30 → 困难成功）' });
    expect(checkDetail(withText)).toBe(withText.text!.trim());
    const fallback = baseCheck({ margin: -12, target: 60, text: '' });
    expect(checkDetail(fallback)).toBe('差值 -12 · 目标 60');
  });
});
