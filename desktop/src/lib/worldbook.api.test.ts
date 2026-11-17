import { beforeEach, describe, expect, it, vi } from 'vitest';

const { invoke } = vi.hoisted(() => ({ invoke: vi.fn() }));
vi.mock('@tauri-apps/api/core', () => ({ invoke }));

import { api } from './api';
import { emptyBinding, emptyWorldEntry } from './worldbook';
import type { WorldEntry } from '../types';

describe('世界书 Tauri 命令接线', () => {
  beforeEach(() => { invoke.mockClear(); });

  it('列表、读取、写入、删除都调用既有命令和参数名', async () => {
    const entry = { ...emptyWorldEntry(1, '港口'), content: '潮声' };
    invoke
      .mockResolvedValueOnce([{ name: '主书', entries: 1 }])
      .mockResolvedValueOnce({ name: '主书', entries: [entry] })
      .mockResolvedValueOnce({ name: '主书', entries: [entry] })
      .mockResolvedValueOnce(true);

    await expect(api.listWorldbooks()).resolves.toEqual([{ name: '主书', entries: 1 }]);
    await expect(api.readWorldbook('主书')).resolves.toEqual({ name: '主书', entries: [entry] });
    await expect(api.writeWorldbook('主书', [entry])).resolves.toEqual({ name: '主书', entries: [entry] });
    await expect(api.deleteWorldbook('主书')).resolves.toBe(true);

    expect(invoke).toHaveBeenNthCalledWith(1, 'list_worldbooks');
    expect(invoke).toHaveBeenNthCalledWith(2, 'read_worldbook', { name: '主书' });
    expect(invoke).toHaveBeenNthCalledWith(3, 'write_worldbook', { name: '主书', entries: [entry] });
    expect(invoke).toHaveBeenNthCalledWith(4, 'delete_worldbook', { name: '主书' });
  });

  it('绑定和用量查询沿用 Kotlin {primary, additional} 模型', async () => {
    const binding = { primary: '主书', additional: ['附书'] };
    const usage = {
      name: '主书',
      cards: [{
        cardId: 'card-1', cardName: '白塔', primaryName: '主书',
        primary: true, additional: false, chats: [],
      }],
    };
    invoke
      .mockResolvedValueOnce(binding)
      .mockResolvedValueOnce(binding)
      .mockResolvedValueOnce(usage);

    await expect(api.getWorldbookBinding('card-1')).resolves.toEqual(binding);
    await expect(api.setWorldbookBinding('card-1', binding)).resolves.toEqual(binding);
    await expect(api.worldbookUsage('主书')).resolves.toEqual(usage);

    expect(invoke).toHaveBeenNthCalledWith(1, 'get_worldbook_binding', { cardId: 'card-1' });
    expect(invoke).toHaveBeenNthCalledWith(2, 'set_worldbook_binding', { cardId: 'card-1', binding });
    expect(invoke).toHaveBeenNthCalledWith(3, 'worldbook_usage', { name: '主书' });
  });

  it('写入后重新读取/列出能看到修改、新增和删除结果', async () => {
    const books = new Map<string, WorldEntry[]>();
    invoke.mockImplementation((command: string, args?: Record<string, unknown>) => {
      const name = args?.name as string | undefined;
      if (command === 'list_worldbooks') {
        return Promise.resolve([...books].map(([book, entries]) => ({ name: book, entries: entries.length })));
      }
      if (command === 'read_worldbook') {
        const entries = name ? books.get(name) : undefined;
        return Promise.resolve(entries ? { name, entries: structuredClone(entries) } : null);
      }
      if (command === 'write_worldbook') {
        const entries = structuredClone(args?.entries as WorldEntry[]);
        books.set(name!, entries);
        return Promise.resolve({ name, entries });
      }
      return Promise.reject(new Error(`unexpected ${command}`));
    });

    const first = { ...emptyWorldEntry(1, '甲'), content: '旧' };
    await api.writeWorldbook('编辑测试', [first]);
    const added = { ...emptyWorldEntry(2, '乙'), content: '新' };
    await api.writeWorldbook('编辑测试', [{ ...first, content: '改' }, added]);
    const reopened = await api.readWorldbook('编辑测试');
    expect(reopened?.entries.map((entry) => [entry.comment, entry.content])).toEqual([
      ['甲', '改'],
      ['乙', '新'],
    ]);
    await expect(api.listWorldbooks()).resolves.toEqual([{ name: '编辑测试', entries: 2 }]);
    await api.writeWorldbook('编辑测试', [added]);
    await expect(api.readWorldbook('编辑测试')).resolves.toEqual({ name: '编辑测试', entries: [added] });
  });

  it('默认绑定不会凭空添加字段', () => {
    expect(emptyBinding()).toEqual({ primary: null, additional: [] });
  });
});