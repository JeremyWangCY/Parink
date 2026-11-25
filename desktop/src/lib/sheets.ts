import type { Sheet, SheetColumn, SheetListEntry } from '../types';

/** 从 DDL 的行尾 `-- 中文注释` 解析列名映射（兼容旧库里逗号导致 label 仍为英文列名的模板）。 */
export function parseDdlColumnLabels(ddl?: string): Record<string, string> {
  if (!ddl) return {};
  const map: Record<string, string> = {};
  for (const rawLine of ddl.split(/\r?\n/)) {
    const match = rawLine.match(/^\s*[`"]?([a-zA-Z_][a-zA-Z0-9_]*)[`"]?\s+[A-Za-z]+.*?--\s*(.+)$/);
    if (!match) continue;
    const col = match[1];
    const comment = match[2].trim().split(/[，,（(]/)[0].trim();
    if (comment && !/^CREATE$/i.test(col)) {
      map[col] = comment;
    }
  }
  return map;
}

/** 获取列的中文展示标签：优先使用非英文 schema label，其次回退到 DDL 注释。 */
export function resolveColumnLabel(sheet: Pick<Sheet, 'ddl'>, column: SheetColumn): string {
  if (column.label && column.label !== column.name) return column.label;
  const fromDdl = parseDdlColumnLabels(sheet.ddl)[column.name];
  return fromDdl || column.label || column.name;
}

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
