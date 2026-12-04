import type { UsageRecord, UsageStageTotals, UsageSummary } from '../types';

interface ModelPrice {
  input: number;
  cached: number;
  output: number;
}

const PRICING_TABLE: [string, ModelPrice][] = [
  ['deepseek-reasoner', { input: 0.55, cached: 0.14, output: 2.19 }],
  ['deepseek', { input: 0.27, cached: 0.07, output: 1.1 }],
  ['claude-opus', { input: 15.0, cached: 1.5, output: 75.0 }],
  ['claude-sonnet', { input: 3.0, cached: 0.3, output: 15.0 }],
  ['claude-haiku', { input: 1.0, cached: 0.1, output: 5.0 }],
  ['gpt-4o-mini', { input: 0.15, cached: 0.075, output: 0.6 }],
  ['gpt-4o', { input: 2.5, cached: 1.25, output: 10.0 }],
  ['gpt-4.1-mini', { input: 0.4, cached: 0.1, output: 1.6 }],
  ['gpt-4.1', { input: 2.0, cached: 0.5, output: 8.0 }],
  ['gemini-2.5-flash', { input: 0.3, cached: 0.075, output: 2.5 }],
  ['gemini-2.5-pro', { input: 1.25, cached: 0.31, output: 10.0 }],
  ['glm', { input: 0.6, cached: 0.11, output: 2.2 }],
  ['kimi', { input: 0.6, cached: 0.15, output: 2.5 }],
  ['qwen', { input: 0.4, cached: 0.1, output: 1.2 }],
];

const STAGE_LABELS: Record<string, string> = {
  plan: '构思',
  write: '正文',
  review: '评审',
  tables: '填表',
  update: '填表',
  summary: '纪要',
  memory: '记忆',
  mvu: '变量结算',
  illustrate: '插图',
  image: '插图',
  distill: '文风提炼',
  probe: '测试',
};

/** 阶段色走单一主色的明度梯度，避免引入全站其它地方不出现的孤立色系。 */
const STAGE_ALPHA: Record<string, number> = {
  plan: 0.45,
  write: 1,
  review: 0.7,
  tables: 0.85,
  summary: 0.55,
  memory: 0.35,
  mvu: 0.62,
  illustrate: 0.78,
  other: 0.25,
};

export function stageColor(stage: string): string {
  const alpha = STAGE_ALPHA[stage] ?? 0.25;
  return `color-mix(in srgb, var(--accent) ${Math.round(alpha * 100)}%, var(--raised))`;
}

export function stageLabel(stage: string): string {
  return STAGE_LABELS[stage] ?? (stage || '其他');
}

export function priceForModel(model: string): ModelPrice | null {
  const bare = model.trim().split('/').pop()?.toLowerCase() ?? '';
  if (!bare) return null;
  let best: [string, ModelPrice] | null = null;
  for (const entry of PRICING_TABLE) {
    if (bare.startsWith(entry[0]) && (!best || entry[0].length > best[0].length)) {
      best = entry;
    }
  }
  return best ? best[1] : null;
}

export function estimateCostUsd(model: string, input: number, cached: number, output: number): number | null {
  const price = priceForModel(model);
  if (!price) return null;
  const fresh = Math.max(0, input - cached);
  return (fresh * price.input + cached * price.cached + output * price.output) / 1_000_000;
}

export function formatCostUsd(usd: number): string {
  if (!Number.isFinite(usd) || usd <= 0) return '';
  return `约 $${usd.toFixed(3)}`;
}

export function summarizeUsage(summary: UsageSummary): {
  cacheHitPct: number;
  firstTokenMillis: number;
  estimatedCostUsd: number;
  stages: (UsageStageTotals & { sharePct: number })[];
} {
  const input = summary.totals.inputTokens || 0;
  const cached = summary.totals.cachedTokens || 0;
  const cacheHitPct = typeof summary.totals.cacheHitPct === 'number'
    ? summary.totals.cacheHitPct
    : input > 0 ? Math.min(100, Math.round((cached * 100) / input)) : 0;

  let firstTokenMillis = summary.totals.firstTokenMillis ?? 0;
  if (!firstTokenMillis && summary.rounds.length > 0) {
    const withFirst = summary.rounds.filter((item) => item.firstTokenMillis > 0);
    if (withFirst.length > 0) {
      firstTokenMillis = Math.round(withFirst.reduce((sum, item) => sum + item.firstTokenMillis, 0) / withFirst.length);
    }
  }

  let estimatedCostUsd = summary.totals.estimatedCostUsd ?? 0;
  const stageList: UsageStageTotals[] = summary.byStage && summary.byStage.length > 0
    ? summary.byStage
    : aggregateStages(summary.rounds);
  if (!summary.totals.estimatedCostUsd && summary.rounds.length > 0) {
    estimatedCostUsd = stageList.reduce((sum, item) => sum + item.costUsd, 0);
  }

  const totalMillis = Math.max(1, stageList.reduce((sum, item) => sum + item.millis, 0));
  const stages = stageList.map((item) => ({
    ...item,
    sharePct: Math.round((item.millis * 100) / totalMillis),
  }));

  return { cacheHitPct, firstTokenMillis, estimatedCostUsd, stages };
}

function aggregateStages(rounds: UsageRecord[]): UsageStageTotals[] {
  const byStage = new Map<string, UsageStageTotals>();
  for (const round of rounds) {
    const key = round.stage?.trim() || 'other';
    const cost = round.costUsd ?? estimateCostUsd(round.model, round.inputTokens, round.cachedTokens, round.outputTokens) ?? 0;
    const existing = byStage.get(key) ?? {
      stage: key,
      calls: 0,
      inputTokens: 0,
      cachedTokens: 0,
      outputTokens: 0,
      millis: 0,
      firstTokenMillis: 0,
      toolCalls: 0,
      costUsd: 0,
    };
    existing.calls += 1;
    existing.inputTokens += round.inputTokens;
    existing.cachedTokens += round.cachedTokens;
    existing.outputTokens += round.outputTokens;
    existing.millis += round.millis;
    if (existing.firstTokenMillis === 0 && round.firstTokenMillis > 0) {
      existing.firstTokenMillis = round.firstTokenMillis;
    }
    existing.toolCalls += round.toolCalls;
    existing.costUsd += cost;
    byStage.set(key, existing);
  }
  return Array.from(byStage.values());
}
