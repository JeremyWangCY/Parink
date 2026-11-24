import { describe, expect, it } from 'vitest';
import { attrTierLabel, formatAttrPairs, parseBaseAttributes, parsePairField } from './sheetAttributes';

describe('sheetAttributes', () => {
  it('parses standard 6 COC base attributes and preserves order + extras', () => {
    const pairs = parseBaseAttributes('敏捷:62；力量:48; 幸运:70');
    expect(pairs.map((p) => p.key)).toEqual(['力量', '敏捷', '体质', '智力', '感知', '魅力', '幸运']);
    expect(pairs[0].value).toBe('48');
    expect(pairs[1].value).toBe('62');
    expect(pairs[2].value).toBe('');
    expect(pairs[6].value).toBe('70');
    expect(formatAttrPairs(pairs)).toBe('力量:48; 敏捷:62; 幸运:70');
  });

  it('maps attribute values to default.json tier labels', () => {
    expect(attrTierLabel('10')).toBe('缺失');
    expect(attrTierLabel('35')).toBe('弱项');
    expect(attrTierLabel('50')).toBe('平均');
    expect(attrTierLabel('72')).toBe('精英');
    expect(attrTierLabel('82')).toBe('极限');
    expect(attrTierLabel('95')).toBe('破格');
    expect(attrTierLabel('')).toBe('');
  });

  it('parses key:value short fields but rejects timestamps, dates and long text', () => {
    expect(parsePairField('沈砚:旧识兼债主')).toEqual([{ key: '沈砚', value: '旧识兼债主' }]);
    expect(parsePairField('黄铜怀表:1；缺口齿轮:2')).toEqual([
      { key: '黄铜怀表', value: '1' },
      { key: '缺口齿轮', value: '2' },
    ]);
    expect(parsePairField('2024-10-02 16:30 ~ 16:42')).toBeNull();
    expect(parsePairField('16:30')).toBeNull();
    expect(parsePairField('他走进来，看了看表：没有说话')).not.toBeNull();
    expect(parsePairField('')).toBeNull();
    expect(parsePairField('第一行\n第二行:值')).toBeNull();
  });
});
