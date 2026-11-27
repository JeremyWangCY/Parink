import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { save as saveDialog } from '@tauri-apps/plugin-dialog';
import { AlertTriangle, Copy, Download, RefreshCw, SlidersHorizontal, Trash2 } from './icons';
import { api, onRuntimeLog } from '../lib/api';
import { Segmented } from './Segmented';
import { Switch } from './Switch';
import { useConfirm } from './ConfirmDialog';
import type {
  LogCategory,
  RuntimeLogConfig,
  RuntimeLogEntry,
  RuntimeLogPage,
  RuntimeLogSummary,
} from '../types';

const CATEGORIES: { id: LogCategory; label: string }[] = [
  { id: 'llm', label: '模型' },
  { id: 'stage', label: '阶段' },
  { id: 'tool', label: '工具' },
  { id: 'table', label: '表格' },
  { id: 'media', label: '媒体' },
  { id: 'script', label: '脚本' },
  { id: 'dice', label: '骰子' },
  { id: 'ipc', label: '系统/IPC' },
];

const CATEGORY_LABEL: Record<string, string> = Object.fromEntries(CATEGORIES.map((c) => [c.id, c.label]));

const LEVEL_OPTIONS = [
  { value: 'all', label: '全部' },
  { value: 'info', label: '信息' },
  { value: 'warn', label: '警告' },
  { value: 'error', label: '报错' },
];

const VIEW_OPTIONS = [
  { value: 'stream', label: '时间流' },
  { value: 'trace', label: '链路瀑布' },
];

export function formatDurationMs(ms: number | null | undefined): string {
  if (ms == null || !Number.isFinite(ms) || ms <= 0) return '0 ms';
  if (ms < 1000) return `${Math.round(ms)} ms`;
  return `${(ms / 1000).toFixed(2)} s`;
}

function formatClock(ts: number): string {
  const d = new Date(ts);
  const pad = (n: number, len = 2) => String(n).padStart(len, '0');
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`;
}

function tryPretty(text: string | null | undefined): string {
  if (!text) return '';
  const trimmed = text.trim();
  if ((trimmed.startsWith('{') && trimmed.endsWith('}')) || (trimmed.startsWith('[') && trimmed.endsWith(']'))) {
    try {
      return JSON.stringify(JSON.parse(trimmed), null, 2);
    } catch {
      return text;
    }
  }
  return text;
}

function buildDiagnosticReport(entry: RuntimeLogEntry, trace: RuntimeLogEntry[]): string {
  const lines = [
    `# Parink 诊断报告`,
    `- 日志 ID: ${entry.id} | Trace: ${entry.traceId}`,
    `- 时间: ${new Date(entry.createdAt).toISOString()}`,
    `- 分类 / 动作: ${entry.category} / ${entry.action} (${entry.level} / ${entry.status})`,
    `- 模型: ${entry.model ?? '—'} | 总耗时: ${formatDurationMs(entry.durationMs)}${entry.ttftMs ? ` | TTFT: ${formatDurationMs(entry.ttftMs)}` : ''}`,
    entry.httpStatus ? `- HTTP 状态: ${entry.httpStatus}` : '',
    entry.errorAnalysis
      ? [
          `\n## 报错分析`,
          `- 错误码: ${entry.errorAnalysis.code} (${entry.errorAnalysis.title})`,
          `- 根因: ${entry.errorAnalysis.rootCause}`,
          entry.errorAnalysis.locationHint ? `- 定位片段: ${entry.errorAnalysis.locationHint}` : '',
          `- 建议: ${entry.errorAnalysis.suggestion}`,
        ].filter(Boolean).join('\n')
      : '',
    entry.errorMessage ? `\n## 原始错误\n${entry.errorMessage}` : '',
    trace.length > 1
      ? `\n## 同链路步骤 (${trace.length})\n` +
        trace.map((step) => `- [${step.level}] ${step.action} · ${formatDurationMs(step.durationMs)} · ${step.summary}`).join('\n')
      : '',
    entry.inputText ? `\n## 输入\n${entry.inputText.slice(0, 4000)}` : '',
    entry.outputText ? `\n## 输出\n${entry.outputText.slice(0, 4000)}` : '',
  ].filter(Boolean);
  return lines.join('\n');
}

interface Props {
  chatId: string | null;
  initialTraceId?: string | null;
  notify: (message: string) => void;
}

export function LogsPanel({ chatId, initialTraceId, notify }: Props) {
  const confirm = useConfirm();
  const [config, setConfig] = useState<RuntimeLogConfig>({
    enabled: true,
    categories: { llm: true, stage: true, tool: true, table: true, media: true, script: true, dice: true, ipc: false },
    maxEntries: 2000,
    maxBodyBytes: 65536,
    capturePayloads: true,
  });
  const [showConfig, setShowConfig] = useState(false);
  const [live, setLive] = useState(true);
  const [level, setLevel] = useState<string>('all');
  const [viewMode, setViewMode] = useState<'stream' | 'trace'>('stream');
  const [selectedCats, setSelectedCats] = useState<string[]>([]);
  const [errorCode, setErrorCode] = useState<string>('');
  const [search, setSearch] = useState('');
  const [slowOnly, setSlowOnly] = useState(false);
  const [onlyCurrentChat, setOnlyCurrentChat] = useState(false);
  const [sortBy, setSortBy] = useState<'time' | 'duration'>('time');
  const [traceFilter, setTraceFilter] = useState<string>(initialTraceId ?? '');

  const [page, setPage] = useState<RuntimeLogPage>({
    items: [],
    total: 0,
    stats: { total: 0, errorCount: 0, warnCount: 0, avgDurationMs: 0, p95DurationMs: 0, maxDurationMs: 0, errorBuckets: [] },
  });
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [detail, setDetail] = useState<RuntimeLogEntry | null>(null);
  const [traceSteps, setTraceSteps] = useState<RuntimeLogEntry[]>([]);
  const [detailTab, setDetailTab] = useState<'diag' | 'input' | 'output' | 'trace'>('diag');
  const refreshTimer = useRef<number | null>(null);

  const queryParams = useMemo(() => ({
    categories: selectedCats.length > 0 ? selectedCats : undefined,
    level: level === 'all' ? undefined : level,
    errorCode: errorCode || undefined,
    search: search.trim() || undefined,
    traceId: traceFilter.trim() || undefined,
    chatId: onlyCurrentChat && chatId ? chatId : undefined,
    minDurationMs: slowOnly ? 2000 : undefined,
    sortBy,
    limit: 200,
    offset: 0,
  }), [selectedCats, level, errorCode, search, traceFilter, onlyCurrentChat, chatId, slowOnly, sortBy]);

  const loadConfig = useCallback(async () => {
    try {
      const cfg = await api.getLogConfig();
      if (cfg) setConfig(cfg);
    } catch { /* ignore */ }
  }, []);

  const loadLogs = useCallback(async () => {
    try {
      const next = await api.queryRuntimeLogs(queryParams);
      if (next) setPage(next);
    } catch (reason) {
      notify(`读取日志失败：${String(reason)}`);
    }
  }, [queryParams, notify]);

  useEffect(() => { void loadConfig(); }, [loadConfig]);
  useEffect(() => { void loadLogs(); }, [loadLogs]);

  // 实时日志推送（防抖合并刷新）
  useEffect(() => {
    if (!live) return;
    let unlisten: (() => void) | null = null;
    void onRuntimeLog(() => {
      if (refreshTimer.current !== null) return;
      refreshTimer.current = window.setTimeout(() => {
        refreshTimer.current = null;
        void loadLogs();
      }, 240);
    }).then((fn) => { unlisten = fn; });
    return () => {
      if (refreshTimer.current !== null) {
        window.clearTimeout(refreshTimer.current);
        refreshTimer.current = null;
      }
      unlisten?.();
    };
  }, [live, loadLogs]);

  useEffect(() => {
    if (selectedId == null) {
      setDetail(null);
      setTraceSteps([]);
      return;
    }
    let cancelled = false;
    void api.getRuntimeLogDetail(selectedId).then(async (entry) => {
      if (cancelled || !entry) return;
      setDetail(entry);
      const steps = await api.getTraceLogs(entry.traceId).catch(() => [] as RuntimeLogEntry[]);
      if (!cancelled) setTraceSteps(steps);
    });
    return () => { cancelled = true; };
  }, [selectedId]);

  const updateConfig = async (patch: Partial<RuntimeLogConfig>) => {
    const next: RuntimeLogConfig = { ...config, ...patch };
    setConfig(next);
    try {
      const saved = await api.saveLogConfig(next);
      if (saved) setConfig(saved);
    } catch (reason) {
      notify(`保存日志配置失败：${String(reason)}`);
    }
  };

  const toggleCaptureCategory = (cat: LogCategory, enabled: boolean) => {
    void updateConfig({ categories: { ...config.categories, [cat]: enabled } });
  };

  const toggleFilterCat = (cat: string) => {
    setSelectedCats((prev) => (prev.includes(cat) ? prev.filter((item) => item !== cat) : [...prev, cat]));
  };

  const handleExport = async () => {
    const path = await saveDialog({
      defaultPath: `Parink-logs-${new Date().toISOString().slice(0, 10)}.jsonl`,
      filters: [{ name: 'Parink 脱敏日志（JSONL）', extensions: ['jsonl'] }],
    });
    if (!path) return;
    try {
      const bytes = await api.exportRuntimeLogs(path, queryParams);
      notify(`已导出脱敏日志（${(bytes / 1024).toFixed(1)} KB）`);
    } catch (reason) {
      notify(`导出失败：${String(reason)}`);
    }
  };

  const handleClear = async () => {
    const confirmed = await confirm({
      title: '清空运行日志',
      message: '确认清空所有已持久化保存的运行日志？此操作不可撤销。',
      confirmLabel: '确认清空',
      tone: 'danger',
    });
    if (!confirmed) return;
    try {
      const count = await api.clearRuntimeLogs(null);
      setSelectedId(null);
      setDetail(null);
      setTraceSteps([]);
      await loadLogs();
      notify(`已清空 ${count} 条日志`);
    } catch (reason) {
      notify(`清空失败：${String(reason)}`);
    }
  };

  const copyText = async (text: string, label: string) => {
    try {
      await navigator.clipboard.writeText(text);
      notify(`已复制${label}`);
    } catch {
      notify('复制失败');
    }
  };

  // 按 traceId 分组用于链路瀑布视图
  const traceGroups = useMemo(() => {
    const map = new Map<string, RuntimeLogSummary[]>();
    for (const item of page.items) {
      const list = map.get(item.traceId) ?? [];
      list.push(item);
      map.set(item.traceId, list);
    }
    return [...map.entries()].map(([traceId, items]) => {
      const ordered = [...items].sort((a, b) => a.createdAt - b.createdAt || a.id - b.id);
      const totalMs = Math.max(...ordered.map((it) => it.durationMs), 1);
      const hasError = ordered.some((it) => it.level === 'error');
      const latestAt = Math.max(...ordered.map((it) => it.createdAt));
      return { traceId, items: ordered, totalMs, hasError, latestAt };
    });
  }, [page.items]);

  const maxRowMs = useMemo(() => Math.max(...page.items.map((it) => it.durationMs), 1), [page.items]);

  return (
    <section className="logs-panel">
      {/* 顶栏控制条 */}
      <div className="logs-toolbar">
        <div className="logs-toolbar-group">
          <span className="logs-switch-item"><Switch checked={config.enabled} onChange={(v) => void updateConfig({ enabled: v })} label="日志采集" /><span>采集</span></span>
          <button
            type="button"
            className={`logs-chip-btn${showConfig ? ' active' : ''}`}
            onClick={() => setShowConfig((v) => !v)}
          >
            <SlidersHorizontal size={13} />采集开关
          </button>
          <span className="logs-switch-item"><Switch checked={live} onChange={setLive} label="实时" /><span>实时</span></span>
        </div>
        <div className="logs-toolbar-group">
          <Segmented options={LEVEL_OPTIONS} value={level} onChange={(v) => { setLevel(v); setErrorCode(''); }} />
          <Segmented options={VIEW_OPTIONS} value={viewMode} onChange={(v) => setViewMode(v as 'stream' | 'trace')} />
        </div>
        <div className="logs-toolbar-group logs-toolbar-actions">
          <input
            type="search"
            className="logs-search"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            placeholder="搜动作 / 模型 / 报错 / Trace…"
          />
          <button type="button" className={`logs-chip-btn${slowOnly ? ' active' : ''}`} onClick={() => setSlowOnly((v) => !v)}>
            慢 &gt;2s
          </button>
          <button
            type="button"
            className={`logs-chip-btn${sortBy === 'duration' ? ' active' : ''}`}
            onClick={() => setSortBy((s) => (s === 'time' ? 'duration' : 'time'))}
          >
            {sortBy === 'duration' ? '按耗时' : '按时间'}
          </button>
          {chatId && (
            <button type="button" className={`logs-chip-btn${onlyCurrentChat ? ' active' : ''}`} onClick={() => setOnlyCurrentChat((v) => !v)}>
              当前对话
            </button>
          )}
          <button type="button" className="icon-button" onClick={() => void loadLogs()} title="刷新"><RefreshCw size={14} /></button>
          <button type="button" className="icon-button" onClick={() => void handleExport()} title="导出脱敏 JSONL"><Download size={14} /></button>
          <button type="button" className="icon-button danger" onClick={() => void handleClear()} title="清空日志"><Trash2 size={14} /></button>
        </div>
      </div>

      {/* 采集开关折叠区 */}
      {showConfig && (
        <div className="logs-config-drawer">
          <div className="logs-config-row">
            <span className="logs-config-label">采集模块</span>
            <div className="logs-switch-grid">
              {CATEGORIES.map((cat) => (
                <span key={cat.id} className="logs-switch-item">
                  <Switch
                    checked={Boolean(config.categories[cat.id])}
                    onChange={(v) => toggleCaptureCategory(cat.id, v)}
                    label={cat.label}
                  />
                  <span>{cat.label}</span>
                </span>
              ))}
            </div>
          </div>
          <div className="logs-config-row">
            <span className="logs-switch-item">
              <Switch
                checked={config.capturePayloads}
                onChange={(v) => void updateConfig({ capturePayloads: v })}
                label="记录输入输出正文"
              />
              <span>记录输入输出正文</span>
            </span>
            <div className="logs-config-inline">
              <span className="logs-config-label">保留条数</span>
              <input
                type="number"
                min={100}
                max={50000}
                step={100}
                style={{ width: 92 }}
                aria-label="保留条数"
                value={config.maxEntries}
                onChange={(e) => {
                  const v = Number(e.target.value);
                  if (Number.isFinite(v) && v >= 100) void updateConfig({ maxEntries: v });
                }}
              />
            </div>
            <div className="logs-config-inline">
              <span className="logs-config-label">单条截断（字节）</span>
              <input
                type="number"
                min={1024}
                max={1048576}
                step={4096}
                style={{ width: 108 }}
                aria-label="单条截断"
                value={config.maxBodyBytes}
                onChange={(e) => {
                  const v = Number(e.target.value);
                  if (Number.isFinite(v) && v >= 1024) void updateConfig({ maxBodyBytes: v });
                }}
              />
            </div>
          </div>
        </div>
      )}

      {/* 指标汇总 + 分类筛选 + 报错归因分布 */}
      <div className="logs-summary-bar">
        <div className="logs-metrics">
          <button type="button" className="logs-metric-card" onClick={() => { setLevel('all'); setErrorCode(''); setTraceFilter(''); }}>
            <small>总条数</small>
            <strong className="mono">{page.stats.total}</strong>
          </button>
          <button
            type="button"
            className={`logs-metric-card${page.stats.errorCount > 0 ? ' has-error' : ''}${level === 'error' ? ' active' : ''}`}
            onClick={() => { setLevel(level === 'error' ? 'all' : 'error'); setErrorCode(''); }}
          >
            <small>报错</small>
            <strong className="mono">{page.stats.errorCount}</strong>
          </button>
          <div className="logs-metric-card">
            <small>平均耗时</small>
            <strong className="mono">{formatDurationMs(page.stats.avgDurationMs)}</strong>
          </div>
          <div className="logs-metric-card">
            <small>P95 / 最慢</small>
            <strong className="mono">{formatDurationMs(page.stats.p95DurationMs)} / {formatDurationMs(page.stats.maxDurationMs)}</strong>
          </div>
        </div>

        <div className="logs-filter-pills">
          {CATEGORIES.map((cat) => (
            <button
              key={cat.id}
              type="button"
              className={`logs-pill${selectedCats.includes(cat.id) ? ' active' : ''}`}
              onClick={() => toggleFilterCat(cat.id)}
            >
              {cat.label}
            </button>
          ))}
          {traceFilter && (
            <button type="button" className="logs-pill active" onClick={() => setTraceFilter('')}>
              Trace: {traceFilter} ×
            </button>
          )}
        </div>

        {page.stats.errorBuckets.length > 0 && (
          <div className="logs-error-buckets">
            <AlertTriangle size={13} />
            {page.stats.errorBuckets.map((bucket) => (
              <button
                key={bucket.code}
                type="button"
                className={`logs-err-chip${errorCode === bucket.code ? ' active' : ''}`}
                onClick={() => {
                  if (errorCode === bucket.code) {
                    setErrorCode('');
                  } else {
                    setLevel('error');
                    setErrorCode(bucket.code);
                  }
                }}
              >
                {bucket.title} <span className="mono">×{bucket.count}</span>
              </button>
            ))}
          </div>
        )}
      </div>

      {/* 主从两栏：左列表 + 右详情 */}
      <div className="logs-split">
        <div className="logs-list">
          {page.items.length === 0 ? (
            <div className="empty-state"><h3>暂无匹配日志</h3></div>
          ) : viewMode === 'stream' ? (
            page.items.map((item) => {
              const pct = Math.min(100, Math.round((item.durationMs / maxRowMs) * 100));
              const slowClass = item.durationMs >= 5000 ? ' slow-high' : item.durationMs >= 1500 ? ' slow-mid' : '';
              return (
                <button
                  key={item.id}
                  type="button"
                  className={`logs-row level-${item.level}${selectedId === item.id ? ' active' : ''}`}
                  onClick={() => setSelectedId(item.id)}
                >
                  <div className="logs-row-top">
                    <span className={`logs-dot level-${item.level}`} />
                    <span className="logs-time mono">{formatClock(item.createdAt)}</span>
                    <span className="logs-cat">{CATEGORY_LABEL[item.category] ?? item.category}</span>
                    <strong className="logs-action mono">{item.action}</strong>
                    {item.errorCode && <span className="logs-err-tag mono">{item.errorCode}</span>}
                    <span className={`logs-dur mono${slowClass}`}>
                      {item.ttftMs ? `TTFT ${formatDurationMs(item.ttftMs)} · ` : ''}
                      {formatDurationMs(item.durationMs)}
                    </span>
                  </div>
                  <div className="logs-row-sub">
                    <span className="logs-summary">{item.summary}</span>
                    {item.model && <span className="logs-model mono">{item.model}</span>}
                  </div>
                  <div className="logs-bar-track"><div className={`logs-bar-fill${slowClass}`} style={{ width: `${Math.max(pct, 2)}%` }} /></div>
                </button>
              );
            })
          ) : (
            traceGroups.map((group) => (
              <div key={group.traceId} className={`logs-trace-card${group.hasError ? ' has-error' : ''}`}>
                <div className="logs-trace-head">
                  <span className="mono">{group.traceId}</span>
                  <span className="mono">{group.items.length} 步 · {formatDurationMs(group.totalMs)}</span>
                </div>
                {group.items.map((step) => {
                  const pct = Math.min(100, Math.max(4, Math.round((step.durationMs / group.totalMs) * 100)));
                  return (
                    <button
                      key={step.id}
                      type="button"
                      className={`logs-trace-step level-${step.level}${selectedId === step.id ? ' active' : ''}`}
                      onClick={() => setSelectedId(step.id)}
                    >
                      <span className={`logs-dot level-${step.level}`} />
                      <span className="logs-cat">{CATEGORY_LABEL[step.category] ?? step.category}</span>
                      <span className="logs-action mono">{step.action}</span>
                      <span className="logs-waterfall-track"><span className="logs-waterfall-bar" style={{ width: `${pct}%` }} /></span>
                      <span className="logs-dur mono">{formatDurationMs(step.durationMs)}</span>
                    </button>
                  );
                })}
              </div>
            ))
          )}
        </div>

        <div className="logs-detail">
          {!detail ? (
            <div className="empty-state"><h3>选择一条日志查看详情</h3></div>
          ) : (
            <>
              <div className="logs-detail-head">
                <div>
                  <div className="logs-detail-title">
                    <span className={`logs-dot level-${detail.level}`} />
                    <strong className="mono">{detail.action}</strong>
                    <span className="logs-cat">{CATEGORY_LABEL[detail.category] ?? detail.category}</span>
                    {detail.httpStatus && <span className="logs-cat mono">HTTP {detail.httpStatus}</span>}
                  </div>
                  <div className="logs-detail-meta mono">
                    <span>{formatClock(detail.createdAt)}</span>
                    <span>Trace: {detail.traceId}</span>
                    {detail.model && <span>{detail.model}</span>}
                  </div>
                </div>
                <button
                  type="button"
                  className="logs-chip-btn"
                  onClick={() => void copyText(buildDiagnosticReport(detail, traceSteps), '诊断报告')}
                >
                  <Copy size={13} />复制诊断
                </button>
              </div>

              <div className="logs-detail-tabs">
                <Segmented
                  options={[
                    { value: 'diag', label: '诊断' },
                    { value: 'input', label: '输入' },
                    { value: 'output', label: '输出' },
                    { value: 'trace', label: `同链路 (${traceSteps.length})` },
                  ]}
                  value={detailTab}
                  onChange={(v) => setDetailTab(v as 'diag' | 'input' | 'output' | 'trace')}
                />
              </div>

              {detailTab === 'diag' && (
                <div className="logs-detail-body">
                  <div className="logs-kv-grid">
                    <div className="logs-kv"><small>总耗时</small><strong className="mono">{formatDurationMs(detail.durationMs)}</strong></div>
                    <div className="logs-kv"><small>首字 TTFT</small><strong className="mono">{detail.ttftMs ? formatDurationMs(detail.ttftMs) : '—'}</strong></div>
                    <div className="logs-kv"><small>Tokens (入/出)</small><strong className="mono">{detail.tokensIn ?? 0} / {detail.tokensOut ?? 0}</strong></div>
                    <div className="logs-kv"><small>状态</small><strong className="mono">{detail.status}</strong></div>
                  </div>

                  {detail.errorAnalysis && (
                    <div className="logs-analysis-card">
                      <div className="logs-analysis-head">
                        <AlertTriangle size={14} />
                        <strong>{detail.errorAnalysis.title}</strong>
                        <span className="logs-err-tag mono">{detail.errorAnalysis.code}</span>
                      </div>
                      <p><strong>根因：</strong>{detail.errorAnalysis.rootCause}</p>
                      {detail.errorAnalysis.locationHint && (
                        <pre className="logs-code-snippet mono">{detail.errorAnalysis.locationHint}</pre>
                      )}
                      <p><strong>排查：</strong>{detail.errorAnalysis.suggestion}</p>
                    </div>
                  )}

                  {detail.errorMessage && (
                    <div className="logs-section-block">
                      <div className="logs-block-head">
                        <span>原始错误</span>
                        <button type="button" className="logs-chip-btn" onClick={() => void copyText(detail.errorMessage ?? '', '错误信息')}><Copy size={12} />复制</button>
                      </div>
                      <pre className="logs-pre mono">{detail.errorMessage}</pre>
                    </div>
                  )}

                  {detail.metaJson && (
                    <div className="logs-section-block">
                      <div className="logs-block-head"><span>元数据</span></div>
                      <pre className="logs-pre mono">{tryPretty(detail.metaJson)}</pre>
                    </div>
                  )}
                </div>
              )}

              {detailTab === 'input' && (
                <div className="logs-detail-body">
                  {detail.inputText ? (
                    <div className="logs-section-block">
                      <div className="logs-block-head">
                        <span className="mono">{detail.inputText.length} 字符</span>
                        <button type="button" className="logs-chip-btn" onClick={() => void copyText(detail.inputText ?? '', '输入')}><Copy size={12} />复制</button>
                      </div>
                      <pre className="logs-pre mono">{tryPretty(detail.inputText)}</pre>
                    </div>
                  ) : (
                    <div className="empty-state"><h3>无输入记录</h3></div>
                  )}
                </div>
              )}

              {detailTab === 'output' && (
                <div className="logs-detail-body">
                  {detail.outputText ? (
                    <div className="logs-section-block">
                      <div className="logs-block-head">
                        <span className="mono">{detail.outputText.length} 字符</span>
                        <button type="button" className="logs-chip-btn" onClick={() => void copyText(detail.outputText ?? '', '输出')}><Copy size={12} />复制</button>
                      </div>
                      <pre className="logs-pre mono">{tryPretty(detail.outputText)}</pre>
                    </div>
                  ) : (
                    <div className="empty-state"><h3>无输出记录</h3></div>
                  )}
                </div>
              )}

              {detailTab === 'trace' && (
                <div className="logs-detail-body">
                  {traceSteps.length === 0 ? (
                    <div className="empty-state"><h3>仅此一条</h3></div>
                  ) : (
                    traceSteps.map((step) => {
                      const maxStep = Math.max(...traceSteps.map((s) => s.durationMs), 1);
                      const pct = Math.min(100, Math.max(4, Math.round((step.durationMs / maxStep) * 100)));
                      return (
                        <button
                          key={step.id}
                          type="button"
                          className={`logs-trace-step level-${step.level}${step.id === detail.id ? ' active' : ''}`}
                          onClick={() => setSelectedId(step.id)}
                        >
                          <span className={`logs-dot level-${step.level}`} />
                          <span className="logs-cat">{CATEGORY_LABEL[step.category] ?? step.category}</span>
                          <span className="logs-action mono">{step.action}</span>
                          <span className="logs-waterfall-track"><span className="logs-waterfall-bar" style={{ width: `${pct}%` }} /></span>
                          <span className="logs-dur mono">{formatDurationMs(step.durationMs)}</span>
                        </button>
                      );
                    })
                  )}
                </div>
              )}
            </>
          )}
        </div>
      </div>
    </section>
  );
}
