import { afterEach, describe, expect, it, vi } from 'vitest';
import { clearErrors, installErrorLogging, recentErrors, recordError } from './errorLog';

afterEach(() => {
  clearErrors();
  vi.restoreAllMocks();
});

describe('errorLog', () => {
  it('记录 Error 的 message 与 stack', () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const error = new Error('boom');
    const record = recordError(error, 'error');
    expect(record.message).toBe('boom');
    expect(record.stack).toContain('boom');
    expect(recentErrors()).toHaveLength(1);
  });

  it('Promise 拒绝的非 Error 值也能记录', () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const record = recordError({ code: 500 }, 'rejection');
    expect(record.source).toBe('rejection');
    expect(record.message).toContain('500');
  });

  it('保留最近 20 条', () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    for (let index = 0; index < 25; index += 1) recordError(`e${index}`, 'error');
    const records = recentErrors();
    expect(records).toHaveLength(20);
    expect(records.at(-1)?.message).toBe('e24');
    expect(records[0].message).toBe('e5');
  });

  it('installErrorLogging 能截获 window 级错误并可卸载', () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const target = new EventTarget() as unknown as Window;
    const uninstall = installErrorLogging(target);
    const event = new Event('error') as Event & { error?: unknown; message?: string };
    event.error = new Error('uncaught');
    target.dispatchEvent(event);
    expect(recentErrors()).toHaveLength(1);
    uninstall();
    target.dispatchEvent(event);
    expect(recentErrors()).toHaveLength(1);
  });
});
