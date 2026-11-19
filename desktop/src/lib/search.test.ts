import { describe, expect, it } from 'vitest';
import { snippetAround } from './search';

describe('snippetAround', () => {
  it('centers snippet around late keyword match with ellipsis', () => {
    const prefix = '甲'.repeat(240);
    const target = '密室钥匙藏在钟表背面';
    const suffix = '乙'.repeat(200);
    const snippet = snippetAround(`${prefix}\n${target}\n${suffix}`, '钟表背面', 80);
    expect(snippet.startsWith('…')).toBe(true);
    expect(snippet.endsWith('…')).toBe(true);
    expect(snippet).toContain('钟表背面');
    expect(snippet.length).toBeLessThanOrEqual(82);
  });

  it('keeps short single-line text unmodified', () => {
    expect(snippetAround('第一行\n第二行', '二', 80)).toBe('第一行 第二行');
  });
});
