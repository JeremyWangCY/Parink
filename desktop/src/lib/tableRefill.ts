import type { Sheet, TableRow } from '../types';

export type TableDiffKind = 'added' | 'deleted' | 'changed';

export interface TableDiffRow {
  key: string;
  kind: TableDiffKind;
  /** 只包含这张表的行；未改动的行不会出现在结果里。 */
  before: string;
  after: string;
}

function value(row: TableRow, column: string): string {
  return (row[column] ?? '').trim();
}

function rowKey(row: TableRow, index: number): string {
  return value(row, 'row_id') || `#${index + 1}`;
}

function columnsOf(sheet: Sheet, rows: TableRow[]): { name: string; label: string }[] {
  const defined = sheet.schema?.columns ?? [];
  if (defined.length > 0) {
    return defined.map((column) => ({ name: column.name, label: column.label }));
  }
  const names = Array.from(new Set(rows.flatMap((row) => Object.keys(row))));
  names.sort((left, right) => {
    if (left === 'row_id') return -1;
    if (right === 'row_id') return 1;
    return left.localeCompare(right);
  });
  return names.map((name) => ({ name, label: name }));
}

function rowText(row: TableRow, columns: { name: string; label: string }[]): string {
  return columns
    .map((column) => {
      const cell = value(row, column.name);
      return `${column.label}：${cell || '—'}`;
    })
    .join(' · ');
}

/**
 * 只比较被重填的这一张表：按 row_id（没有时按位置）对齐，新增 / 删除 / 改值各成一条。
 * 未变化行不返回，供弹窗直接渲染真 UI 差异。
 */
export function diffTableRows(sheet: Sheet, beforeRows: TableRow[], afterRows: TableRow[]): TableDiffRow[] {
  const columns = columnsOf(sheet, [...beforeRows, ...afterRows]);
  const before = new Map(beforeRows.map((row, index) => [rowKey(row, index), row]));
  const after = new Map(afterRows.map((row, index) => [rowKey(row, index), row]));
  const keys = [...before.keys(), ...[...after.keys()].filter((key) => !before.has(key))];
  const rows: TableDiffRow[] = [];
  for (const key of keys) {
    const previous = before.get(key);
    const next = after.get(key);
    if (!previous && next) {
      rows.push({ key, kind: 'added', before: '', after: rowText(next, columns) });
    } else if (previous && !next) {
      rows.push({ key, kind: 'deleted', before: rowText(previous, columns), after: '' });
    } else if (previous && next && rowText(previous, columns) !== rowText(next, columns)) {
      rows.push({
        key,
        kind: 'changed',
        before: rowText(previous, columns),
        after: rowText(next, columns),
      });
    }
  }
  return rows;
}
