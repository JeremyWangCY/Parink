import { describe, expect, it } from 'vitest';
import pkg from '../../package.json';
import { APP_VERSION } from './version';

/**
 * issue #12：版本号以前散在 package.json / Cargo.toml / tauri.conf.json / 关于页里，各写各的。
 * 这里钉住前端这一侧——构建注入的 APP_VERSION 必须等于 package.json 的 version，
 * 而 package.json 又由 scripts/check-version.mjs 与 tauri.conf.json 对齐。
 */
describe('APP_VERSION', () => {
  it('是 tauri.conf.json 注入的语义化版本，且与 package.json 一致', () => {
    expect(APP_VERSION).toMatch(/^\d+\.\d+\.\d+$/);
    expect(APP_VERSION).toBe(pkg.version);
  });

  it('不再是 0.1.0 这类过期兜底值', () => {
    expect(APP_VERSION).not.toBe('0.1.0');
  });
});
