import { useEffect, useState } from 'react';
import { api } from '../lib/api';
import type { ModelProfile, Sheet, SheetRefillResult, TableData, TableRow } from '../types';
import { diffTableRows } from '../lib/tableRefill';
import { RefreshCw, RotateCcw, X } from './icons';

interface Props {
  chatId: string;
  sheet: Sheet;
  rows: TableRow[];
  onClose: () => void;
  onSaved: (data: TableData) => void;
}

/**
 * 单表重填入口：只向后台请求被点的那一张表。失败时不关闭、不覆盖，
 * 保留上一次成功的 before/after，用户可直接重试。
 */
export function SheetRefillDialog({ chatId, sheet, rows, onClose, onSaved }: Props) {
  const [profiles, setProfiles] = useState<ModelProfile[]>([]);
  const [profileId, setProfileId] = useState('');
  const [guidance, setGuidance] = useState('');
  const [running, setRunning] = useState(false);
  const [error, setError] = useState('');
  const [result, setResult] = useState<SheetRefillResult | null>(null);

  useEffect(() => {
    let live = true;
    void api.listProfiles()
      .then((list) => {
        if (!live) return;
        setProfiles(list);
        setProfileId((current) => current || list[0]?.id || '');
      })
      .catch((reason) => { if (live) setError(String(reason)); });
    return () => { live = false; };
  }, []);

  const run = async () => {
    if (!profileId) { setError('先在设置里添加模型配置'); return; }
    setRunning(true);
    setError('');
    try {
      const next = await api.refillSheet(chatId, sheet.name, profileId, null, guidance.trim() || null);
      setResult(next);
      onSaved(next.data);
    } catch (reason) {
      setError(String(reason));
    } finally {
      setRunning(false);
    }
  };

  const failed = Boolean(result && result.failures.length > 0);
  const diff = result && !failed ? diffTableRows(sheet, result.before, result.after) : [];
  const stateText = error
    ? '失败：数据库仍是上一次成功结果，可直接重试。'
    : failed
      ? 'SQL 未通过：本次没有写入，数据库仍是上一次成功结果。'
      : result
        ? (result.changed === 0 ? '模型没有改动这张表；数据库保持原样。' : `已写回「${sheet.name}」；其他表未改动。`)
        : `当前 ${rows.length} 行 · 只改这一张表，其他表保持原样。`;

  return <div className="review-backdrop sheet-refill-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget && !running) onClose(); }}>
    <section className="review-dialog sheet-refill-dialog" role="dialog" aria-modal="true" aria-label={`重填 ${sheet.name}`}>
      <header>
        <div><span className="eyebrow">SHEET REFILL</span><h2>重填「{sheet.name}」</h2><p>{sheet.schema?.table ?? sheet.name} · 读其他表作参考，只写回这一张</p></div>
        <button className="icon-button" disabled={running} onClick={onClose} aria-label="关闭重填"><X size={18} /></button>
      </header>
      <div className="sheet-refill-body">
        <p className={error || failed ? 'sheet-refill-state failed' : 'sheet-refill-state'}>{stateText}</p>
        <div className="form-grid two">
          <label>使用模型<select value={profileId} disabled={running} onChange={(event) => setProfileId(event.target.value)}>
            {profiles.length === 0 && <option value="">未配置</option>}
            {profiles.map((profile) => <option key={profile.id} value={profile.id}>{profile.serviceName ? `${profile.serviceName} · ` : ''}{profile.model || profile.name}</option>)}
          </select></label>
          <label>上次填错在哪里（可选）<textarea rows={4} disabled={running} value={guidance} onChange={(event) => setGuidance(event.target.value)} placeholder="例如：漏了受伤状态；不要把已离场的人写回来。只针对这张表。" /></label>
        </div>
        {error && <p className="error-banner">{error}</p>}
        {failed && <div className="sheet-refill-failures"><strong>本次未写入</strong><p>修好 SQL 或模型输出后点「重试」；上一次成功结果没有被覆盖。</p><ul>{result!.failures.map((failure, index) => <li key={index}>{failure}</li>)}</ul></div>}
        {result && !failed && <div className="sheet-refill-result">
          <div className="panel-heading"><span>重填前后</span><span>{diff.length === 0 ? '没有行差异' : `这张表 ${diff.length} 处变化`}</span></div>
          {diff.length === 0 ? <p className="muted small">模型没有产生行级改动；其他表也没有被写入。</p> : <div className="sheet-refill-diff">
            {diff.map((item) => <article key={`${item.kind}-${item.key}`} className={`diff-row ${item.kind}`}>
              <span>{item.key}</span>
              <div><del>{item.before || '（新增行）'}</del><ins>{item.after || '（删除行）'}</ins></div>
            </article>)}
          </div>}
        </div>}
      </div>
      <footer>
        <span className="muted small">{result ? '可保留结果继续对比，或再次重填。' : '失败不会写库；可直接重试。'}</span>
        <button className="secondary" disabled={running} onClick={onClose}>关闭</button>
        <button className="primary" disabled={running || !profileId} onClick={() => void run()}>
          {running ? <RefreshCw size={14} className="spin" /> : error || result ? <RotateCcw size={14} /> : <RefreshCw size={14} />}
          {running ? '重填中…' : error ? '重试' : result ? '再次重填' : '开始重填'}
        </button>
      </footer>
    </section>
  </div>;
}
