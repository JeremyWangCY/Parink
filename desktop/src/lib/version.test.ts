import { describe, expect, it } from 'vitest';
import pkg from '../../package.json';
import { APP_VERSION, compareSemver, pickPlatformAsset } from './version';

describe('APP_VERSION & update checker', () => {
  it('是 tauri.conf.json 注入的语义化版本，且与 package.json 一致', () => {
    expect(APP_VERSION).toMatch(/^\d+\.\d+\.\d+$/);
    expect(APP_VERSION).toBe(pkg.version);
    expect(APP_VERSION).not.toBe('0.1.0');
  });

  it('compares SemVer accurately including v-prefix and prereleases', () => {
    expect(compareSemver('v0.2.1', '0.2.0')).toBe(1);
    expect(compareSemver('0.3.0', '0.2.9')).toBe(1);
    expect(compareSemver('0.2.0', 'v0.2.0')).toBe(0);
    expect(compareSemver('0.1.9', '0.2.0')).toBe(-1);
    expect(compareSemver('0.2.1-beta.1', '0.2.0')).toBe(1);
  });

  it('picks matching Windows (.exe) and Android (.apk) release assets', () => {
    const assets = [
      { name: 'Parink_0.2.1_x64-setup.exe', browser_download_url: 'https://example.com/win.exe' },
      { name: 'Parink_0.2.1_arm64.apk', browser_download_url: 'https://example.com/android.apk' },
    ];
    expect(pickPlatformAsset(assets, 'windows')?.name).toBe('Parink_0.2.1_x64-setup.exe');
    expect(pickPlatformAsset(assets, 'android')?.name).toBe('Parink_0.2.1_arm64.apk');
  });
});
