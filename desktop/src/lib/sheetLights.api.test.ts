import { beforeEach, describe, expect, it, vi } from 'vitest';

const { invoke } = vi.hoisted(() => ({ invoke: vi.fn() }));
vi.mock('@tauri-apps/api/core', () => ({ invoke }));

import { api } from './api';
import { sheetLightState, toggleSheetLight } from './sheetLights';
import type { Sheet, SheetExport } from '../types';

const blue: SheetExport = {
  inject: true, split: false, name: '', keywords: [], index: [], indexName: '',
  template: '', indexTemplate: '', activeColumn: null, activeValues: [],
};

const sheet: Sheet = {
  name: '任务表', ddl: 'CREATE TABLE tasks (row_id INTEGER PRIMARY KEY)',
  note: '', examples: '', periodic: false, keyed: false, index: [], export: blue, schema: null,
};

describe('状态灯 Tauri 命令接线', () => {
  beforeEach(() => { invoke.mockClear(); });

  it('点击切换写入 export，命令返回后立即刷新，重读仍是新状态', async () => {
    let stored: Sheet[] = [structuredClone(sheet)];
    invoke.mockImplementation((command: string, args?: Record<string, unknown>) => {
      if (command === 'update_sheet_export') {
        const exportConfig = structuredClone(args?.export as SheetExport);
        stored = stored.map((item) => item.name === args?.sheet
          ? { ...item, export: exportConfig, keyed: exportConfig.split, index: [...exportConfig.index] }
          : item);
        return Promise.resolve(structuredClone(stored));
      }
      if (command === 'sheet_detail') return Promise.resolve(structuredClone(stored));
      return Promise.reject(new Error(`unexpected ${command}`));
    });

    const next = toggleSheetLight(stored[0]);
    const returned = await api.updateSheetExport('默认表格', '任务表', next);
    expect(invoke).toHaveBeenCalledWith('update_sheet_export', {
      template: '默认表格', sheet: '任务表', export: next,
    });
    expect(returned[0].export).toEqual(next);
    expect(returned[0].keyed).toBe(true);
    expect(sheetLightState(returned[0]).label).toBe('绿灯·触发');

    const reread = await api.sheetDetail('默认表格');
    expect(reread[0].export).toEqual(next);
    expect(sheetLightState(reread[0]).label).toBe('绿灯·触发');
  });
});
