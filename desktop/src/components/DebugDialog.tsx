import { useEffect, useState } from 'react';
import { Check, LoaderCircle, Search, X } from './icons';
import { api } from '../lib/api';
import type { DebugReport } from '../types';

interface Props {
  open: boolean;
  chatId: string | null;
  messageId: number | null;
  profileId: string;
  onClose: () => void;
  onApplied: () => Promise<void>;
  notify: (message: string) => void;
}

const CAUSE_LABELS: Record<string, string> = {
  card: '卡的问题',
  app: 'App 问题',
  model: '模型服务问题',
  usage: '用法问题',
};

export function DebugDialog({ open, chatId, messageId, profileId, onClose, onApplied, notify }: Props) {
  const [problem, setProblem] = useState('');
  const [running, setRunning] = useState(false);
  const [report, setReport] = useState<DebugReport | null>(null);
  const [error, setError] = useState('');
  const [applying, setApplying] = useState(false);
  const [applied, setApplied] = useState(false);

  useEffect(() => {
    if (!open) return;
    setProblem('');
    setReport(null);
    setError('');
    setApplied(false);
  }, [open, chatId, messageId]);

  if (!open || !chatId) return null;

  const run = async () => {
    setRunning(true);
    setError('');
    setReport(null);
    setApplied(false);
    try {
      const result = await api.runDebugger(chatId, messageId, problem, profileId);
      setReport(result);
    } catch (reason) {
      setError(String(reason));
    } finally {
      setRunning(false);
    }
  };

  const applyRegex = async () => {
    if (!report?.regex) return;
    setApplying(true);
    try {
      await api.applyDebuggerRegex(chatId, report.regex);
      await onApplied();
      setApplied(true);
      notify('已将调试给出的正则修复写入改造配置并启用');
    } catch (reason) {
      setError(`应用失败：${String(reason)}`);
    } finally {
      setApplying(false);
    }
  };

  return (
    <div className="review-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget && !running) onClose(); }}>
      <section className="review-dialog" role="dialog" aria-label="游玩调试">
        <header>
          <div>
            <h2>游玩调试</h2>
            <p>只读排查这一楼的原文、显示渲染、变量快照、请求上下文与正则规则。</p>
          </div>
          <button className="icon-button" disabled={running} onClick={onClose} aria-label="关闭"><X size={18} /></button>
        </header>
        <div className="settings-form" style={{ padding: '16px 18px', overflowY: 'auto' }}>
          <label>
            哪里不对
            <textarea
              rows={3}
              value={problem}
              disabled={running}
              onChange={(event) => setProblem(event.target.value)}
              placeholder="状态栏没显示、标签露出来了、变量没变……（可留空直接排查本楼）"
            />
          </label>
          {error && <p className="error-banner">{error}</p>}
          {report && (
            <div className="diagnostic-card" style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
                <strong>{CAUSE_LABELS[report.cause] ?? report.cause}</strong>
                {report.calls && report.calls.length > 0 && (
                  <small className="muted">工具取证：{report.calls.join(' → ')}</small>
                )}
              </div>
              <p style={{ margin: 0, whiteSpace: 'pre-wrap' }}>{report.diagnosis}</p>
              {report.fix && <p style={{ margin: 0, fontWeight: 500, whiteSpace: 'pre-wrap' }}>{report.fix}</p>}
              {report.regex && report.regex.length > 0 && (
                <pre style={{ margin: 0, maxHeight: 160, overflow: 'auto', fontSize: 'var(--fs-help)' }}>
                  {JSON.stringify(report.regex, null, 2)}
                </pre>
              )}
            </div>
          )}
        </div>
        <footer>
          <span />
          <div style={{ display: 'flex', gap: 8 }}>
            {report?.regex && report.regex.length > 0 && (
              <button className="secondary" disabled={applying || applied} onClick={() => void applyRegex()}>
                <Check size={14} />{applied ? '已应用正则' : applying ? '应用中…' : '应用正则修改'}
              </button>
            )}
            <button className="primary" disabled={running} onClick={() => void run()}>
              {running ? <LoaderCircle size={14} className="spin" /> : <Search size={14} />}
              {running ? '调试中…' : report ? '重新调试' : '开始调试'}
            </button>
          </div>
        </footer>
      </section>
    </div>
  );
}
