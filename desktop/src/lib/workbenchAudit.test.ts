import { describe, expect, it } from 'vitest';
import type { WorldEntry } from '../types';
import { auditExternalCard, auditExternalWorldbook } from './workbenchAudit';

function entry(patch: Partial<WorldEntry>): WorldEntry {
  return {
    id: 1,
    comment: '条目',
    content: '正文内容',
    constant: false,
    selective: false,
    enabled: true,
    keys: ['关键词'],
    secondaryKeys: [],
    position: 'before_char',
    insertionOrder: 100,
    raw: {},
    ...patch,
  };
}

describe('workbenchAudit 程序级体检', () => {
  it('世界书：识别常驻预算、空关键词、单字泛化关键词与次关键词防误触', () => {
    const clean = auditExternalWorldbook([
      entry({ comment: '总览', constant: true, keys: [], content: '精炼舞台总纲。' }),
      entry({ comment: '人物', constant: false, selective: true, keys: ['林雾'], secondaryKeys: ['茶馆'] }),
    ]);
    expect(clean.every((c) => c.status === 'pass')).toBe(true);
    expect(clean.some((c) => c.id === 'selective_guard')).toBe(true);

    const issues = auditExternalWorldbook([
      entry({ comment: '无词条', constant: false, keys: [] }),
      entry({ comment: '单字条', constant: false, keys: ['剑'], content: '细节素材未给，留待剧情展开。' }),
    ]);
    expect(issues.find((c) => c.id === 'constant_budget')?.status).toBe('warn');
    expect(issues.find((c) => c.id === 'trigger_keys')?.status).toBe('warn');
    expect(issues.find((c) => c.id === 'broad_keys')?.status).toBe('warn');
    expect(issues.find((c) => c.id === 'ooc_leak')?.status).toBe('warn');

    const overSelective = auditExternalWorldbook([
      entry({ comment: '总览', constant: true, keys: [] }),
      entry({ comment: 'A', selective: true, keys: ['势力A'], secondaryKeys: ['词1'] }),
      entry({ comment: 'B', selective: true, keys: ['势力B'], secondaryKeys: ['词2'] }),
      entry({ comment: 'C', selective: true, keys: ['势力C'], secondaryKeys: ['词3'] }),
    ]);
    expect(overSelective.find((c) => c.id === 'selective_overuse')?.status).toBe('warn');
  });

  it('角色卡：校验核心四项与 First Playable 开场白防抢话', () => {
    const good = auditExternalCard(
      {
        data: {
          description: '旧城守夜人',
          personality: '克制敏锐',
          scenario: '雨夜钟楼',
          first_mes: '雨点沿着青石台阶汇成细流，他停在钟楼铁门前，将半截残破的怀表推到灯影之下，抬眼望向来人，等待对方的回应。空气里弥漫着潮湿的铁锈与陈茶气息，远处三点十七分的钟声尚未落下。',
        },
      },
      [entry({ comment: '总览', constant: true, keys: [] })],
    );
    expect(good.every((c) => c.status === 'pass')).toBe(true);

    const hijacked = auditExternalCard(
      {
        data: {
          description: '守夜人',
          personality: '冷静',
          scenario: '钟楼',
          first_mes: '雨下得很大，你点头答应并接过怀表转身离开。',
        },
      },
      [],
    );
    expect(hijacked.find((c) => c.id === 'first_playable')?.status).toBe('warn');
  });
});
