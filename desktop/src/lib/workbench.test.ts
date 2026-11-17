import { describe, expect, it } from 'vitest';
import type { ReviewItem } from '../types';
import {
  classifyAcceptItems,
  FIXED_ACCEPT_TITLES,
  groupReviewItems,
  MAX_APPENDED_ACCEPT,
  stepStatusMap,
  WORKBENCH_STEPS,
} from './workbench';

describe('WORKBENCH_STEPS', () => {
  it('follows the canonical order: 盘点 → 读卡分析 → 记录表+阶段 → 世界书 → 正则+预设+开场白 → 验收修正 → 保存', () => {
    expect(WORKBENCH_STEPS.map((step) => step.id)).toEqual([
      'inventory',
      'read_analyze',
      'sheets_guide',
      'book',
      'regex_opening',
      'review_fix',
      'save',
    ]);
  });

  it('ships a non-empty fixed checklist that model items cannot remove', () => {
    expect(FIXED_ACCEPT_TITLES.length).toBeGreaterThanOrEqual(4);
    const verdict = classifyAcceptItems(['随便写点什么']);
    expect(verdict.accepted.some((item) => FIXED_ACCEPT_TITLES.includes(item))).toBe(false);
  });
});

describe('classifyAcceptItems', () => {
  it('accepts a concrete executable appended item', () => {
    const verdict = classifyAcceptItems(['人物表能记下主要角色的好感度，一行一个角色']);
    expect(verdict.accepted).toHaveLength(1);
    expect(verdict.rejected).toHaveLength(0);
  });

  it('rejects the ninth appended item with an over-limit reason', () => {
    const proposed = Array.from({ length: 9 }, (_, index) => `记录表「人物」要记下第 ${index + 1} 位主要角色的好感度`);
    const verdict = classifyAcceptItems(proposed);
    expect(verdict.accepted).toHaveLength(MAX_APPENDED_ACCEPT);
    expect(verdict.rejected).toHaveLength(1);
    expect(verdict.rejected[0].reason).toContain('上限');
  });

  it('rejects vague and out-of-scope items with reasons', () => {
    const verdict = classifyAcceptItems([
      '写得更好一点',
      '给开场白补一段初遇剧情',
      '改一下聊天预设的条目',
      '优化一下整体文风',
    ]);
    expect(verdict.accepted).toHaveLength(0);
    expect(verdict.rejected).toHaveLength(4);
    expect(verdict.rejected.some((item) => item.reason.includes('模糊') || item.reason.includes('简短'))).toBe(true);
    expect(verdict.rejected.some((item) => item.reason.includes('开场白剧情'))).toBe(true);
    expect(verdict.rejected.some((item) => item.reason.includes('预设'))).toBe(true);
  });

  it('rejects duplicates of fixed items', () => {
    const verdict = classifyAcceptItems([FIXED_ACCEPT_TITLES[0]]);
    expect(verdict.accepted).toHaveLength(0);
    expect(verdict.rejected[0].reason).toContain('重复');
  });
});

describe('groupReviewItems', () => {
  it('splits fixed / added / rejected rows and keeps rejection reasons', () => {
    const review: ReviewItem[] = [
      { item: '阶段要求齐全', pass: true, note: '', source: 'fixed' },
      { item: '人物表能记下好感度', pass: false, note: '缺好感度列', source: 'added' },
      { item: '给开场白补一段初遇剧情', pass: false, note: '开场白剧情文字与原卡内容不归本步改', source: 'rejected' },
    ];
    const grouped = groupReviewItems(review);
    expect(grouped.fixed).toHaveLength(1);
    expect(grouped.added).toHaveLength(1);
    expect(grouped.rejected).toHaveLength(1);
    expect(grouped.rejected[0].note).toContain('不归本步改');
  });
});

describe('stepStatusMap', () => {
  it('indexes step statuses by id and keeps reason', () => {
    const map = stepStatusMap([
      { id: 'book', label: '世界书', state: 'degraded', reason: 'JSON 解析失败', attempts: 2 },
    ]);
    expect(map.book?.state).toBe('degraded');
    expect(map.book?.reason).toBe('JSON 解析失败');
  });
});
