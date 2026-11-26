import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { formatDurationMs, LogsPanel } from './LogsPanel';
import { ConfirmProvider } from './ConfirmDialog';

vi.mock('../lib/api', () => ({
  api: {
    getLogConfig: vi.fn(async () => ({
      enabled: true,
      categories: { llm: true, stage: true, tool: true, table: true, media: true, script: true, dice: true, ipc: false },
      maxEntries: 2000,
      maxBodyBytes: 65536,
      capturePayloads: true,
    })),
    saveLogConfig: vi.fn(async (cfg) => cfg),
    queryRuntimeLogs: vi.fn(async () => ({
      items: [],
      total: 0,
      stats: { total: 0, errorCount: 0, warnCount: 0, avgDurationMs: 0, p95DurationMs: 0, maxDurationMs: 0, errorBuckets: [] },
    })),
    getRuntimeLogDetail: vi.fn(async () => null),
    getTraceLogs: vi.fn(async () => []),
    clearRuntimeLogs: vi.fn(async () => 0),
    exportRuntimeLogs: vi.fn(async () => 0),
  },
  onRuntimeLog: vi.fn(async () => () => {}),
}));

vi.mock('@tauri-apps/plugin-dialog', () => ({
  save: vi.fn(async () => null),
}));

describe('LogsPanel & SettingsCenter placement', () => {
  it('formats durations cleanly', () => {
    expect(formatDurationMs(0)).toBe('0 ms');
    expect(formatDurationMs(420)).toBe('420 ms');
    expect(formatDurationMs(3910)).toBe('3.91 s');
    expect(formatDurationMs(null)).toBe('0 ms');
  });

  it('renders toolbar controls, metrics, and category pills', () => {
    const html = renderToStaticMarkup(
      <ConfirmProvider>
        <LogsPanel chatId="chat-1" notify={vi.fn()} />
      </ConfirmProvider>,
    );
    expect(html).toContain('日志采集');
    expect(html).toContain('采集开关');
    expect(html).toContain('时间流');
    expect(html).toContain('链路瀑布');
    expect(html).toContain('总条数');
    expect(html).toContain('报错');
    expect(html).toContain('平均耗时');
    expect(html).toContain('系统/IPC');
  });

  it('places the logs tab at the very bottom of SettingsCenter nav', () => {
    const src = readFileSync(fileURLToPath(new URL('./SettingsCenter.tsx', import.meta.url)), 'utf8');
    const match = src.match(/const tabs:[\s\S]*?\[([\s\S]*?)\];/);
    expect(match).toBeTruthy();
    const ids = [...match![1].matchAll(/id:\s*'([^']+)'/g)].map((m) => m[1]);
    expect(ids[ids.length - 1]).toBe('logs');
    expect(ids[ids.length - 2]).toBe('about');
  });
});
