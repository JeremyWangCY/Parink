import { useEffect, useState } from 'react';
import { api } from '../lib/api';
import type { ModelProfile, Sheet, SheetRefillResult, TableData, TableRow } from '../types';
import { diffTableRows } from '../lib/tableRefill';
import { RefreshCw, RotateCcw, X } from './icons';
import { Select } from './Select';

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
    if (!profileId) { setError('请先在设置中心添加模型配置'); return; }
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
    ? '执行失败：数据未变更，可直接重试。'
    : failed
      ? 'SQL 校验未通过：未写入数据库，保留原有数据。'
      : result
        ? (result.changed === 0 ? '模型未对该表产生修改，数据保持不变。' : `已写回「${sheet.name}」，其余表未受影响。`)
        : `当前 ${rows.length} 行 · 仅重填当前表，其余表保持不变。`;

  return <div className="review-backdrop sheet-refill-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget && !running) onClose(); }}>
    <section className="review-dialog sheet-refill-dialog" role="dialog" aria-modal="true" aria-label={`重填 ${sheet.name}`}>
      <header>
        <div><h2>重填「{sheet.name}」</h2><p>{sheet.schema?.table ?? sheet.name}</p></div>
        <button className="icon-button" disabled={running} onClick={onClose} aria-label="关闭重填"><X size={18} /></button>
      </header>
      <div className="sheet-refill-body">
        <p className={error || failed ? 'sheet-refill-state failed' : 'sheet-refill-state'}>{stateText}</p>
        <div className="form-grid two">
          <label>使用模型<Select
            value={profileId}
            disabled={running}
            onChange={setProfileId}
            ariaLabel="使用模型"
            options={profiles.length === 0
              ? [{ value: '', label: '未配置' }]
              : profiles.map((profile) => ({
                  value: profile.id,
                  label: `${profile.serviceName ? `${profile.serviceName} · ` : ''}${profile.model || profile.name}`,
                }))}
          /></label>
          <label>修正说明（可选）<textarea rows={4} disabled={running} value={guidance} onChange={(event) => setGuidance(event.target.value)} placeholder="例如：补充受伤状态；不要恢复已离场角色（仅作用于当前表）。" /></label>
        </div>
        {error && <p className="error-banner">{error}</p>}
        {failed && <div className="sheet-refill-failures"><strong>本次未写入</strong><p>调整修正说明或模型后点击「重试」，原有数据未被覆盖。</p><ul>{result!.failures.map((failure, index) => <li key={index}>{failure}</li>)}</ul></div>}
        {result && !failed && <div className="sheet-refill-result">
          <div className="panel-heading"><span>重填前后</span><span>{diff.length === 0 ? '没有行差异' : `共 ${diff.length} 处变更`}</span></div>
          {diff.length === 0 ? <p className="muted small">未产生行级变更，其余表未受影响。</p> : <div className="sheet-refill-diff">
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
