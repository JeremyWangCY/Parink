import { useEffect, useState } from 'react';
import { Check, RefreshCw, RotateCcw, X } from './icons';
import { api } from '../lib/api';
import type { DiffLine, ReviewRecord } from '../types';

interface Props {
  open: boolean;
  record: ReviewRecord | null;
  isLastFloor?: boolean;
  onClose: () => void;
  onApply: (text: string) => Promise<void>;
  onRestore: () => Promise<void>;
  onRewrite?: (feedback: string) => Promise<void>;
  onRerun?: () => Promise<void>;
}

type DiffKind = 'added' | 'deleted' | 'changed';

/** 后端 DiffLine 不带 kind：before 为空即新增，after 为空即删除，两者都有即改写。 */
function diffKind(line: DiffLine): DiffKind {
  if (line.before === '') return 'added';
  if (line.after === '') return 'deleted';
  return 'changed';
}

export function ReviewDialog({ open, record, isLastFloor, onClose, onApply, onRestore, onRewrite, onRerun }: Props) {
  const [diff, setDiff] = useState<DiffLine[]>([]);
  const [diffError, setDiffError] = useState('');
  const [diffLoading, setDiffLoading] = useState(false);

  useEffect(() => {
    if (!record) return;
    let active = true;
    setDiffLoading(true);
    setDiffError('');
    api.textDiff(record.original, record.revised)
      .then((lines) => { if (active) { setDiff(lines); setDiffLoading(false); } })
      .catch((reason) => { if (active) { setDiff([]); setDiffError(String(reason)); setDiffLoading(false); } });
    return () => { active = false; };
  }, [record]);

  if (!open || !record) return null;
  return <div className="review-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
    <section className="review-dialog">
      <header><div><h2>正文评审</h2></div><button className="icon-button" onClick={onClose}><X size={18} /></button></header>
      <div className="review-summary"><div className={`score ${record.score !== null && record.score < 6 ? 'low' : ''}`}><span>评分</span><strong>{record.score ?? '—'}</strong><small>/ 10</small></div><div><strong>问题</strong>{record.issues.length ? <ul>{record.issues.map((issue, index) => <li key={index}>{issue}</li>)}</ul> : <p>没有需要整段重写的问题。</p>}</div><div><strong>改动</strong><p>{record.fixes.length} 条建议 · {record.applied} 条可安全应用</p></div></div>
      <div className="review-diff">
        {diffLoading ? <p className="muted">正在对照原文与修订…</p>
          : diffError ? <p className="error-banner">{diffError}</p>
          : diff.length === 0 ? <p className="muted">这次评审没有改动任何正文。</p>
          : diff.map((line) => {
            const kind = diffKind(line);
            return <article key={line.line} className={`diff-row ${kind}`}>
              <span>{line.line}</span>
              <div>
                {line.before !== '' && <del>{line.before}</del>}
                {line.after !== '' && <ins>{line.after}</ins>}
              </div>
            </article>;
          })}
      </div>
      <footer>
        <button onClick={() => void onRestore()}><RotateCcw size={14} />恢复原文</button>
        {onRerun && <button type="button" onClick={() => void onRerun()}><RefreshCw size={14} />重新评审</button>}
        {isLastFloor && record.issues.length > 0 && onRewrite && (
          <button type="button" onClick={() => void onRewrite(record.issues.join('；'))}>按问题重写</button>
        )}
        <button className="primary" onClick={() => void onApply(record.revised)}><Check size={15} />应用修订</button>
      </footer>
    </section>
  </div>;
}
