import { describe, expect, it } from 'vitest';
import type { Sheet, SheetExport, TableRow } from '../types';
import {
  effectiveExport,
  lightLabel,
  rowLight,
  sheetLightState,
  shortLightLabel,
  toggleRowLight,
  toggleSheetLight,
} from './sheetLights';

function sheet(exportConfig: SheetExport | null, keyed = false): Sheet {
  return {
    name: '任务表',
    ddl: 'CREATE TABLE tasks (row_id INTEGER PRIMARY KEY, 任务名称 TEXT UNIQUE, 状态标签 TEXT)',
    note: '',
    examples: '',
    periodic: false,
    keyed,
    index: ['任务名称'],
    export: exportConfig,
    schema: {
      table: 'tasks',
      label: '任务表',
      maxRows: null,
      columns: [
        { name: 'row_id', label: 'row_id', notNull: false, unique: true, integer: true },
        { name: '任务名称', label: '任务名称', notNull: false, unique: true, integer: false },
        { name: '状态标签', label: '状态标签', notNull: false, unique: false, integer: false },
      ],
    },
  };
}

const blue: SheetExport = {
  inject: true, split: false, name: '', keywords: [], index: ['任务名称'], indexName: '',
  template: '', indexTemplate: '', activeColumn: null, activeValues: [],
};
const green: SheetExport = { ...blue, split: true, keywords: ['任务名称'] };

const rows: TableRow[] = [
  { row_id: '1', 任务名称: '修灯', 状态标签: '进行中' },
  { row_id: '2', 任务名称: '送信', 状态标签: '未开始' },
  { row_id: '3', 任务名称: '旧账', 状态标签: '已完成' },
];

describe('蓝绿灯状态语义', () => {
  it('文案与 Kotlin 一致', () => {
    expect(lightLabel('blue')).toBe('蓝灯·常驻');
    expect(lightLabel('green')).toBe('绿灯·触发');
    expect(lightLabel('off')).toBe('不注入世界书');
    expect(shortLightLabel('blue')).toBe('蓝灯');
    expect(shortLightLabel('green')).toBe('绿灯');
  });

  it('不拆行 = 整表蓝灯，拆行 = 行绿灯，inject=false = 关闭', () => {
    expect(sheetLightState(sheet(blue), rows).label).toBe('蓝灯·常驻');
    expect(sheetLightState(sheet(green), rows).label).toBe('绿灯·触发');
    const off = sheet({ ...green, inject: false });
    expect(sheetLightState(off, rows).light).toBe('off');
    expect(rowLight(off, rows[0])).toBe('off');
  });

  it('activeValues 命中的行是蓝灯，其余是绿灯', () => {
    const active = sheet({ ...green, activeColumn: '状态标签', activeValues: ['未开始', '进行中'] });
    expect(rowLight(active, rows[0])).toBe('blue');
    expect(rowLight(active, rows[1])).toBe('blue');
    expect(rowLight(active, rows[2])).toBe('green');
    const state = sheetLightState(active, rows);
    expect(state.blueRows).toBe(2);
    expect(state.greenRows).toBe(1);
    expect(state.detail).toContain('状态标签 = 未开始 / 进行中');
  });

  it('整表点击切换后文字立即变成另一状态', () => {
    const before = sheet(blue);
    const next = toggleSheetLight(before);
    expect(next.split).toBe(true);
    expect(sheetLightState({ ...before, export: next }, rows).label).toBe('绿灯·触发');
    expect(sheetLightState({ ...before, export: toggleSheetLight({ ...before, export: next }) }, rows).label).toBe('蓝灯·常驻');
  });

  it('点击某行：整表蓝灯 → 只把该行变绿（其余行蓝灯常驻）', () => {
    const next = toggleRowLight(sheet(blue), rows, 1)!;
    expect(next.split).toBe(true);
    expect(next.activeColumn).toBe('row_id');
    expect(next.activeValues).toEqual(['1', '3']);
    const after = sheet(next);
    expect(rowLight(after, rows[0])).toBe('blue');
    expect(rowLight(after, rows[1])).toBe('green');
    expect(rowLight(after, rows[2])).toBe('blue');
  });

  it('点击某行：绿灯 → 蓝灯，再点一次回到绿灯，并立即反映', () => {
    const once = toggleRowLight(sheet(green), rows, 0)!;
    expect(once.activeValues).toEqual(['1']);
    expect(rowLight(sheet(once), rows[0])).toBe('blue');
    const twice = toggleRowLight(sheet(once), rows, 0)!;
    expect(twice.activeValues).toEqual([]);
    expect(rowLight(sheet(twice), rows[0])).toBe('green');
    expect(sheetLightState(sheet(twice), rows).label).toBe('绿灯·触发');
  });

  it('按状态标签的蓝灯行，点击后固定成 row_id 选择，不改写表数据', () => {
    const active = sheet({ ...green, activeColumn: '状态标签', activeValues: ['进行中'] });
    const next = toggleRowLight(active, rows, 1)!;
    expect(next.activeColumn).toBe('row_id');
    expect(next.activeValues).toEqual(['1', '2']);
    expect(rows.map((row) => row.状态标签)).toEqual(['进行中', '未开始', '已完成']);
  });

  it('旧模板没有 export 时按 keyed/index 回退', () => {
    const legacy = sheet(null, true);
    expect(effectiveExport(legacy).split).toBe(true);
    expect(effectiveExport(legacy).index).toEqual(['任务名称']);
  });
});
