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
          <dl className="usage-summary-grid">
            <div><dt>调用次数</dt><dd>{totals?.calls ?? 0}</dd></div>
            <div><dt>输入 tokens</dt><dd>{totals?.inputTokens ?? 0}</dd></div>
            <div><dt>缓存命中</dt><dd>{stats.cacheHitPct}%</dd></div>
            <div><dt>输出 tokens</dt><dd>{totals?.outputTokens ?? 0}</dd></div>
            <div><dt>工具调用</dt><dd>{totals?.toolCalls ?? 0}</dd></div>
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
          <div className="usage-table" role="table" aria-label="逐次调用明细">
            <div className="usage-table-head" role="row">
              <span role="columnheader">阶段</span>
              <span role="columnheader">模型</span>
              <span role="columnheader">输入 → 输出</span>
              <span role="columnheader">耗时</span>
              <span role="columnheader">首字</span>
              <span role="columnheader">费用</span>
            </div>
            {summary.rounds.slice(-12).reverse().map((record, index) => (
              <div className="usage-table-row" role="row" key={`${record.at}-${index}`}>
                <span role="cell" className="usage-stage">{usageStageLabel(record.stage) || stageLabels[record.stage] || record.stage}</span>
                <span role="cell" className="usage-model">{record.model || '—'}</span>
                <span role="cell" className="usage-num">{record.inputTokens} → {record.outputTokens}</span>
                <span role="cell" className="usage-num">{record.millis}ms</span>
                <span role="cell" className="usage-num">{record.firstTokenMillis}ms</span>
                <span role="cell" className="usage-num">{record.costUsd ? formatCostUsd(record.costUsd).replace('约 ', '') : '—'}</span>
              </div>
            ))}
          </div>
        </>
      )}
    </section>
  );
}
