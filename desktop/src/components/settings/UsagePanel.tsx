import { useCallback, useEffect, useState } from 'react';
import { Activity, RefreshCw } from '../icons';
import { api } from '../../lib/api';
import { formatCostUsd, stageColor, stageLabel as usageStageLabel, summarizeUsage } from '../../lib/usage';
import type { UsageSummary } from '../../types';
import { stageLabels } from './shared';

export function UsagePanel({ notify }: { notify: (message: string) => void }) {
  const [summary, setSummary] = useState<UsageSummary | null>(null);
  const [loading, setLoading] = useState(false);
  const load = useCallback(async () => {
    setLoading(true);
    try {
      setSummary(await api.usageStats());
    } catch (reason) {
      notify(`用量读取失败：${String(reason)}`);
    } finally {
      setLoading(false);
    }
  }, [notify]);
  useEffect(() => { void load(); }, [load]);
  const totals = summary?.totals;
  const stats = summary ? summarizeUsage(summary) : null;
  const formattedCost = stats ? formatCostUsd(stats.estimatedCostUsd) : '';
  return (
    <section className="settings-section">
      <div className="toolbar-row"><button onClick={() => void load()}>{loading ? <RefreshCw size={15} className="spin" /> : <RefreshCw size={15} />}刷新</button></div>
      {!summary || summary.rounds.length === 0 || !stats ? <div className="empty-state"><Activity size={32} /><h3>暂无用量记录</h3></div> : (
        <>
          <dl className="run-details">
            <div><dt>调用次数</dt><dd>{totals?.calls ?? 0}</dd></div>
            <div><dt>输入 tokens</dt><dd>{totals?.inputTokens ?? 0}</dd></div>
            <div><dt>缓存 tokens</dt><dd>{totals?.cachedTokens ?? 0}（命中 {stats.cacheHitPct}%）</dd></div>
            <div><dt>输出 tokens</dt><dd>{totals?.outputTokens ?? 0}</dd></div>
            <div><dt>工具调用次数</dt><dd>{totals?.toolCalls ?? 0}</dd></div>
            <div><dt>平均首字</dt><dd>{stats.firstTokenMillis}ms</dd></div>
            <div><dt>总耗时</dt><dd>{((totals?.millis ?? 0) / 1000).toFixed(1)}s</dd></div>
            <div><dt>估算费用</dt><dd>{formattedCost || '—'}</dd></div>
          </dl>
          {stats.stages.length > 0 && (
            <div className="usage-stages-panel">
              <div className="usage-stage-bar" role="img" aria-label="阶段耗时占比条">
                {stats.stages.map((st) => (
                  <span
                    key={st.stage}
                    style={{ width: `${Math.max(4, st.sharePct)}%`, background: stageColor(st.stage) }}
                    title={`${usageStageLabel(st.stage)} · ${(st.millis / 1000).toFixed(1)}s (${st.sharePct}%)`}
                  />
                ))}
              </div>
              <div className="usage-stage-legend">
                {stats.stages.map((st) => (
                  <span key={st.stage} className="usage-stage-pill">
                    <i style={{ background: stageColor(st.stage) }} />
                    {usageStageLabel(st.stage)} · {st.calls} 次 · {(st.millis / 1000).toFixed(1)}s ({st.sharePct}%)
                    {st.costUsd > 0 ? ` · ${formatCostUsd(st.costUsd)}` : ''}
                  </span>
                ))}
              </div>
            </div>
          )}
          <div className="usage-rounds">
            {summary.rounds.slice(-12).reverse().map((record, index) => (
              <div className="usage-row" key={`${record.at}-${index}`}>
                <span className="usage-stage">{usageStageLabel(record.stage) || stageLabels[record.stage] || record.stage}</span>
                <span className="usage-model">{record.model || '—'}</span>
                <span className="usage-tokens">
                  {record.inputTokens} → {record.outputTokens} · {record.millis}ms · 首字 {record.firstTokenMillis}ms
                  {record.toolCalls ? ` · 工具 ${record.toolCalls}` : ''}
                  {record.costUsd ? ` · ${formatCostUsd(record.costUsd)}` : ''}
                </span>
              </div>
            ))}
          </div>
        </>
      )}
    </section>
  );
}
