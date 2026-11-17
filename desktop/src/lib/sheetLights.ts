import type { Sheet, SheetExport, TableRow } from '../types';

export type Light = 'blue' | 'green';
export type LightState = Light | 'off';

export const ROW_ID = 'row_id';

/** 完整状态文案与 Kotlin `RoundStats` 一致。 */
export function lightLabel(light: LightState): string {
  if (light === 'blue') return '蓝灯·常驻';
  if (light === 'green') return '绿灯·触发';
  return '不注入世界书';
}

/** 表格行内空间小，仍保留文字，不只靠颜色。 */
export function shortLightLabel(light: LightState): string {
  if (light === 'blue') return '蓝灯';
  if (light === 'green') return '绿灯';
  return '关闭';
}

/** 旧模板没有 `export` 时按 Kotlin `TableLights.export` 用 keyed / index 回退。 */
export function effectiveExport(sheet: Sheet): SheetExport {
  return sheet.export ?? {
    inject: true,
    split: sheet.keyed,
    name: '',
    keywords: [],
    index: [...sheet.index],
    indexName: '',
    template: '',
    indexTemplate: '',
    activeColumn: null,
    activeValues: [],
  };
}

function columnName(sheet: Sheet, wanted: string | null): string | null {
  if (!wanted) return null;
  return sheet.schema?.columns.find((column) => column.label === wanted || column.name === wanted)?.name ?? wanted;
}

function isActiveRow(sheet: Sheet, row: TableRow, exportConfig: SheetExport): boolean {
  const column = columnName(sheet, exportConfig.activeColumn);
  if (!column) return false;
  const value = (row[column] ?? '').trim();
  return value.length > 0 && exportConfig.activeValues.some((item) => item.trim() === value);
}

export function rowLight(sheet: Sheet, row: TableRow): LightState {
  const exportConfig = effectiveExport(sheet);
  if (!exportConfig.inject) return 'off';
  if (!exportConfig.split) return 'blue';
  return isActiveRow(sheet, row, exportConfig) ? 'blue' : 'green';
}

export interface SheetLightState {
  light: LightState;
  label: string;
  detail: string;
  blueRows: number;
  greenRows: number;
}

export function sheetLightState(sheet: Sheet, rows: TableRow[] = []): SheetLightState {
  const exportConfig = effectiveExport(sheet);
  if (!exportConfig.inject) {
    return { light: 'off', label: lightLabel('off'), detail: '检定 / 选项表按 Kotlin 规则保持关闭', blueRows: 0, greenRows: 0 };
  }
  if (!exportConfig.split) {
    return {
      light: 'blue',
      label: lightLabel('blue'),
      detail: '整表内容每轮常驻注入',
      blueRows: rows.length,
      greenRows: 0,
    };
  }
  const blueRows = rows.filter((row) => rowLight(sheet, row) === 'blue').length;
  const greenRows = Math.max(0, rows.length - blueRows);
  const active = exportConfig.activeColumn;
  const detail = active === ROW_ID
    ? `${blueRows} 行蓝灯常驻，${greenRows} 行绿灯触发；索引常驻蓝灯`
    : active
      ? `「${active} = ${exportConfig.activeValues.join(' / ')}」的行蓝灯常驻；其余行关键词触发；索引常驻蓝灯`
      : `关键词命中的行注入全文（绿灯）；索引常驻蓝灯`;
  return { light: 'green', label: lightLabel('green'), detail, blueRows, greenRows };
}

/** 点击整表状态灯：蓝灯（整表常驻）↔ 绿灯（按行触发）。 */
export function toggleSheetLight(sheet: Sheet): SheetExport {
  const exportConfig = effectiveExport(sheet);
  return { ...exportConfig, split: !exportConfig.split };
}

/** 点击某行状态灯：把该行加入 / 移出蓝灯常驻集合；切换后仍是合法的 Kotlin SheetExport。 */
export function toggleRowLight(sheet: Sheet, rows: TableRow[], index: number): SheetExport | null {
  const exportConfig = effectiveExport(sheet);
  if (!exportConfig.inject || !rows[index]) return null;
  const rid = (rows[index][ROW_ID] ?? '').trim();
  if (!rid) return null;
  const current = new Set(
    exportConfig.split && exportConfig.activeColumn === ROW_ID
      ? exportConfig.activeValues.map((value) => value.trim()).filter(Boolean)
      : rows
        .filter((row) => rowLight(sheet, row) === 'blue')
        .map((row) => (row[ROW_ID] ?? '').trim())
        .filter(Boolean),
  );
  if (rowLight(sheet, rows[index]) === 'blue') current.delete(rid); else current.add(rid);
  const ordered = rows
    .map((row) => (row[ROW_ID] ?? '').trim())
    .filter((value) => value && current.has(value));
  const extras = [...current].filter((value) => !ordered.includes(value));
  return {
    ...exportConfig,
    split: true,
    activeColumn: ROW_ID,
    activeValues: [...ordered, ...extras],
  };
}
