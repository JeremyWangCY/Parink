import { describe, expect, it } from 'vitest';
import type { ReviewItem, StepStatus } from '../types';
import {
  classifyAcceptItems,
  failureSummary,
  FIXED_ACCEPT_TITLES,
  groupReviewItems,
  hasResumePoint,
  INIT_STEP_IDS,
  lockAcceptChecklist,
  MAX_APPENDED_ACCEPT,
  pendingSteps,
  stepStatusMap,
  WORKBENCH_STEPS,
} from './workbench';

describe('WORKBENCH_STEPS', () => {
  it('follows the canonical order: 盘点 → 读卡分析 → 阶段要求 → 世界书 → 正则+开场白 → 验收修正 → 保存', () => {
    expect(WORKBENCH_STEPS.map((step) => step.id)).toEqual([
      'inventory',
      'read_analyze',
      'sheets_guide',
      'book',
      'regex_opening',
      'review_fix',
      'save',
    ]);
    expect(WORKBENCH_STEPS.map((step) => step.label)).toEqual([
      '盘点',
      '读卡分析',
      '阶段要求',
      '世界书',
      '正则+开场白',
      '验收修正',
      '保存',
    ]);
  });

  it('ships the four card-track fixed items aligned with backend', () => {
    expect(FIXED_ACCEPT_TITLES).toEqual([
      '阶段要求齐全',
      '正文要求写明 <contents>',
      '阶段要求和世界书用统一标签',
      '开场白原样保留',
    ]);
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

  it('treats zero appended items as a valid boundary', () => {
    // 追加 0 条：靠程序固定清单兜底，不报错、不产生被拒项。
    const verdict = classifyAcceptItems([]);
    expect(verdict.accepted).toHaveLength(0);
    expect(verdict.rejected).toHaveLength(0);
    const locked = lockAcceptChecklist([]);
    expect(locked.added).toHaveLength(0);
    expect(locked.rejected).toHaveLength(0);
    expect(locked.accept).toEqual(FIXED_ACCEPT_TITLES);
  });

  it('accepts exactly eight appended items and rejects nothing', () => {
    const proposed = Array.from({ length: MAX_APPENDED_ACCEPT }, (_, index) => `记录表「人物」要记下第 ${index + 1} 位主要角色的好感度`);
    const verdict = classifyAcceptItems(proposed);
    expect(verdict.accepted).toHaveLength(MAX_APPENDED_ACCEPT);
    expect(verdict.rejected).toHaveLength(0);
  });

  it('rejects a repeated appended item as a duplicate', () => {
    const item = '人物表能记下主要角色的好感度，一行一个角色';
    const verdict = classifyAcceptItems([item, item]);
    expect(verdict.accepted).toHaveLength(1);
    expect(verdict.rejected).toHaveLength(1);
    expect(verdict.rejected[0].reason).toContain('重复');
  });

  it('rejects dual <content>/<contents> compatibility demands outside regex', () => {
    const verdict = classifyAcceptItems([
      '正则必须同时兼容旧 <content> 与新 <contents> 标签',
      '阶段要求禁止出现旧 <content> 标签残留',
    ]);
    expect(verdict.accepted).toEqual(['阶段要求禁止出现旧 <content> 标签残留']);
    expect(verdict.rejected).toHaveLength(1);
    expect(verdict.rejected[0].reason).toContain('双兼容');
  });
});

describe('lockAcceptChecklist', () => {
  it('restores every fixed item and keeps the program order', () => {
    // 模拟模型/前端把固定项删掉，只留一条模糊项。
    const locked = lockAcceptChecklist(['只留这一条']);
    expect(locked.accept.slice(0, FIXED_ACCEPT_TITLES.length)).toEqual(FIXED_ACCEPT_TITLES);
    expect(locked.added).toHaveLength(0);
    expect(locked.accept).not.toContain('只留这一条');
    expect(locked.rejected[0].reason.length).toBeGreaterThan(0);
  });

  it('caps appended items at eight and reports the overflow', () => {
    const proposed = Array.from({ length: 10 }, (_, index) => `记录表「人物」要记下第 ${index + 1} 位主要角色的好感度`);
    const locked = lockAcceptChecklist(proposed);
    expect(locked.added).toHaveLength(MAX_APPENDED_ACCEPT);
    expect(locked.rejected).toHaveLength(2);
    expect(locked.accept).toHaveLength(FIXED_ACCEPT_TITLES.length + MAX_APPENDED_ACCEPT);
  });

  it('cannot be tricked into adding fixed titles as appended items', () => {
    const locked = lockAcceptChecklist([FIXED_ACCEPT_TITLES[0], FIXED_ACCEPT_TITLES[0]]);
    expect(locked.accept).toEqual(FIXED_ACCEPT_TITLES);
    expect(locked.added).toHaveLength(0);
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

describe('INIT_STEP_IDS', () => {
  it('covers every step except the manual save button', () => {
    expect(INIT_STEP_IDS).toEqual(WORKBENCH_STEPS.filter((step) => step.id !== 'save').map((step) => step.id));
  });
});

describe('pendingSteps（断点续跑）', () => {
  it('runs everything on a fresh profile', () => {
    expect(pendingSteps([])).toEqual(INIT_STEP_IDS);
  });

  it('skips steps already marked success and keeps the failed one', () => {
    const statuses: StepStatus[] = [
      { id: 'inventory', label: '盘点', state: 'success', reason: null, attempts: 0 },
      { id: 'read_analyze', label: '读卡分析', state: 'success', reason: null, attempts: 2 },
      { id: 'sheets_guide', label: '阶段要求', state: 'degraded', reason: '阶段要求缺：填表', attempts: 2 },
    ];
    const pending = pendingSteps(statuses);
    expect(pending).toEqual(['sheets_guide', 'book', 'regex_opening', 'review_fix']);
  });

  it('ignores finished steps when force-restarting', () => {
    const statuses: StepStatus[] = [{ id: 'inventory', label: '盘点', state: 'success', reason: null, attempts: 0 }];
    expect(pendingSteps(statuses, true)).toEqual(INIT_STEP_IDS);
  });
});

describe('hasResumePoint', () => {
  it('is false with no progress and true once a step succeeded', () => {
    expect(hasResumePoint([])).toBe(false);
    expect(hasResumePoint([{ id: 'inventory', label: '盘点', state: 'success', reason: null, attempts: 0 }])).toBe(true);
    expect(hasResumePoint([{ id: 'book', label: '世界书', state: 'degraded', reason: 'x', attempts: 2 }])).toBe(false);
  });
});

describe('failureSummary', () => {
  it('names the step and surfaces the persisted reason', () => {
    const statuses: StepStatus[] = [
      { id: 'book', label: '世界书', state: 'degraded', reason: '世界书 edit 条目缺正文', attempts: 2 },
      { id: 'regex_opening', label: '正则+开场白', state: 'failed', reason: '正则改动不是数组', attempts: 2 },
    ];
    const summary = failureSummary(statuses, ['book', 'regex_opening']);
    expect(summary).toContain('世界书：世界书 edit 条目缺正文');
    expect(summary).toContain('正则+开场白：正则改动不是数组');
  });

  it('falls back to a readable placeholder when the reason is missing', () => {
    expect(failureSummary([], ['book'])).toContain('世界书：未知原因');
  });
});
