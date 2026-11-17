import type { SheetColumn, SheetListEntry } from '../types';

/// 列表项摘要：表数 + 表名清单；无表名时只给表数。
export function summarizeEntry(entry: SheetListEntry): string {
  const labels = entry.labels.filter((label) => label && label.trim());
  return labels.length > 0 ? `${entry.sheets} 表 · ${labels.join('、')}` : `${entry.sheets} 表`;
}

/// 列类型：core `SheetColumn.integer` 为真归 INTEGER，其余按 TEXT。
export function columnType(column: SheetColumn): string {
  return column.integer ? 'INTEGER' : 'TEXT';
}

/// 列约束徽标：唯一 / 非空 / 可空。
export function columnFlags(column: SheetColumn): string[] {
  const flags: string[] = [];
  if (column.unique) flags.push('唯一');
  flags.push(column.notNull ? '非空' : '可空');
  return flags;
}

/// 列定义一行的完整文案：列名 · 类型 · 约束。
export function describeColumn(column: SheetColumn): string {
  const label = column.label || column.name;
  const flags = columnFlags(column).join(' · ');
  return `${label}（${column.name}）· ${columnType(column)}${flags ? ` · ${flags}` : ''}`;
}
