import { describe, expect, it } from 'vitest';
import { estimateCostUsd, formatCostUsd, priceForModel, summarizeUsage } from './usage';

describe('usage pricing and round stats parity', () => {
  it('matches Kotlin Pricing.kt longest prefix after stripping vendor/', () => {
    expect(priceForModel('openai/gpt-4o-mini-2024')?.output).toBe(0.6);
    expect(priceForModel('gpt-4o')?.input).toBe(2.5);
    expect(priceForModel('deepseek/deepseek-reasoner')?.output).toBe(2.19);
    expect(priceForModel('anthropic/claude-sonnet-4-5')?.cached).toBe(0.3);
    expect(priceForModel('unknown-local-model')).toBeNull();
  });

  it('computes USD cost and formats cents vs dollars like RoundStats.kt', () => {
    const cost = estimateCostUsd('deepseek-chat', 1_000_000, 500_000, 100_000);
    expect(cost).not.toBeNull();
    expect(cost!).toBeCloseTo(0.28, 6);
    expect(formatCostUsd(0.0042)).toBe('约 0.42¢');
    expect(formatCostUsd(0.284)).toBe('约 $0.284');
    expect(formatCostUsd(0)).toBe('');
  });

  it('summarizes fallback stage breakdown and cache hit rate for minimal mocks', () => {
    const stats = summarizeUsage({
      totals: { inputTokens: 1000, cachedTokens: 600, outputTokens: 200, calls: 2, millis: 4000, toolCalls: 1 },
      rounds: [
        { at: 1, chatId: 'c1', stage: 'plan', model: 'gpt-4o-mini', inputTokens: 400, cachedTokens: 200, outputTokens: 50, millis: 1000, firstTokenMillis: 250, toolCalls: 1 },
        { at: 2, chatId: 'c1', stage: 'write', model: 'deepseek-chat', inputTokens: 600, cachedTokens: 400, outputTokens: 150, millis: 3000, firstTokenMillis: 450, toolCalls: 0 },
      ],
    });
    expect(stats.cacheHitPct).toBe(60);
    expect(stats.firstTokenMillis).toBe(350);
    expect(stats.estimatedCostUsd).toBeGreaterThan(0);
    expect(stats.stages.map((s) => `${s.stage}:${s.sharePct}`)).toEqual(['plan:25', 'write:75']);
  });
});
