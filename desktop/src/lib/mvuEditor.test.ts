import { describe, expect, it } from 'vitest';
import { parseVariablesJson, setVariableAtPath, valueAtPath } from './mvuEditor';

describe('mvuEditor structured variable parsing & patching', () => {
  it('unwraps stat_data into grouped leaves and preserves MVU [value, desc] tuples', () => {
    const raw = JSON.stringify({
      stat_data: {
        当前阶段: ['导入', '五态阶段：日常/导入/怪谈/结算'],
        灵力: [5, '青行灯灵力 0-5'],
        角色状态: {
          白川绮罗香: {
            好感度: 32,
            在场: true,
          },
        },
        背包: ['护身符', '翻盖手机'],
      },
    });

    const parsed = parseVariablesJson(raw);
    expect(parsed.ok).toBe(true);
    expect(parsed.totalCount).toBe(5);
    expect(parsed.groups.map((g) => g.name)).toEqual(['基础状态', '角色状态 · 白川绮罗香']);

    const phase = parsed.groups[0].items.find((item) => item.key === '当前阶段')!;
    expect(phase.isMvuTuple).toBe(true);
    expect(phase.value).toBe('导入');
    expect(phase.mvuDesc).toContain('五态阶段');

    // Patch MVU tuple value while keeping its description intact
    const updated = setVariableAtPath(raw, ['stat_data', '灵力'], 4, true);
    const reparsed = JSON.parse(updated);
    expect(reparsed.stat_data['灵力']).toEqual([4, '青行灯灵力 0-5']);

    // Patch nested boolean
    const updated2 = setVariableAtPath(updated, ['stat_data', '角色状态', '白川绮罗香', '在场'], false, false);
    const parsed2 = parseVariablesJson(updated2);
    expect(valueAtPath(parsed2.root, ['stat_data', '角色状态', '白川绮罗香', '在场'])).toBe(false);
  });

  it('gracefully reports invalid JSON without throwing', () => {
    const res = parseVariablesJson('{ broken json');
    expect(res.ok).toBe(false);
    expect(res.groups).toEqual([]);
  });
});
