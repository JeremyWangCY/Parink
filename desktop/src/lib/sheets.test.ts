import { describe, expect, it } from 'vitest';
import { columnFlags, columnType, describeColumn, summarizeEntry } from './sheets';
import type { SheetColumn, SheetListEntry } from '../types';

function entry(overrides: Partial<SheetListEntry> = {}): SheetListEntry {
  return {
    name: '默认表格',
    active: false,
    sheets: 3,
    labels: ['人物表', '物品表'],
    updatedAt: 0,
    ...overrides,
  };
}

function column(overrides: Partial<SheetColumn> = {}): SheetColumn {
  return {
    name: 'row_id',
    label: '编号',
    notNull: true,
    unique: false,
    integer: true,
    ...overrides,
  };
}

describe('表格列表摘要', () => {
  it('joins labels with 、', () => {
    expect(summarizeEntry(entry())).toBe('3 表 · 人物表、物品表');
  });
  it('falls back to sheet count when labels are empty', () => {
    expect(summarizeEntry(entry({ labels: [] }))).toBe('3 表');
    expect(summarizeEntry(entry({ labels: ['', '  '] }))).toBe('3 表');
  });
});

describe('列定义格式化', () => {
  it('maps integer to INTEGER and otherwise TEXT', () => {
    expect(columnType(column({ integer: true }))).toBe('INTEGER');
    expect(columnType(column({ integer: false }))).toBe('TEXT');
  });
  it('builds unique / not-null / nullable flags', () => {
    expect(columnFlags(column({ unique: true, notNull: true }))).toEqual(['唯一', '非空']);
    expect(columnFlags(column({ unique: false, notNull: false }))).toEqual(['可空']);
  });
  it('describes a column with label, name, type and flags', () => {
    expect(describeColumn(column({ unique: true, notNull: true })))
      .toBe('编号（row_id）· INTEGER · 唯一 · 非空');
  });
});
