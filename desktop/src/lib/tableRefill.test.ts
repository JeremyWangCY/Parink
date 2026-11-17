import { describe, expect, it } from 'vitest';
import type { Sheet, TableRow } from '../types';
import { diffTableRows } from './tableRefill';

const sheet: Sheet = {
  name: '角色表',
  ddl: 'CREATE TABLE actors (row_id INTEGER PRIMARY KEY, 姓名 TEXT, 状态 TEXT)',
  note: '',
  examples: '',
  periodic: false,
  keyed: false,
  index: [],
  export: null,
  schema: {
    table: 'actors',
    label: '角色表',
    maxRows: null,
    columns: [
      { name: 'row_id', label: '行号', notNull: true, unique: false, integer: true },
      { name: '姓名', label: '姓名', notNull: false, unique: false, integer: false },
      { name: '状态', label: '状态', notNull: false, unique: false, integer: false },
    ],
  },
};

const before: TableRow[] = [
  { row_id: '1', 姓名: '艾拉', 状态: '受伤' },
  { row_id: '2', 姓名: '沈知遥', 状态: '待命' },
];
const after: TableRow[] = [
  { row_id: '1', 姓名: '艾拉', 状态: '痊愈' },
  { row_id: '2', 姓名: '沈知遥', 状态: '待命' },
  { row_id: '3', 姓名: '顾临', 状态: '抵达' },
];

describe('单表前后差异', () => {
  it('只列出这张表里改过的行、新增行，跳过未变行', () => {
    const diff = diffTableRows(sheet, before, after);
    expect(diff.map((item) => [item.key, item.kind])).toEqual([
      ['1', 'changed'],
      ['3', 'added'],
    ]);
    expect(diff[0].before).toContain('状态：受伤');
    expect(diff[0].after).toContain('状态：痊愈');
    expect(diff[1].after).toContain('姓名：顾临');
    expect(diff.some((item) => item.key === '2')).toBe(false);
  });

  it('删除行显示 before，不伪造 after', () => {
    const diff = diffTableRows(sheet, before, [before[0]]);
    expect(diff).toHaveLength(1);
    expect(diff[0]).toMatchObject({ key: '2', kind: 'deleted', after: '' });
    expect(diff[0].before).toContain('沈知遥');
  });

  it('没有差异时返回空列表，方便 UI 明确说“保持原样”', () => {
    expect(diffTableRows(sheet, before, before)).toEqual([]);
  });

  it('行没有 row_id 时按位置对齐，不把整表当成新增', () => {
    const loose: Sheet = { ...sheet, schema: { ...sheet.schema!, columns: sheet.schema!.columns.slice(1) } };
    const oldRows = [{ 姓名: '艾拉', 状态: '受伤' }];
    const newRows = [{ 姓名: '艾拉', 状态: '痊愈' }];
    const diff = diffTableRows(loose, oldRows, newRows);
    expect(diff).toHaveLength(1);
    expect(diff[0].kind).toBe('changed');
  });
});
