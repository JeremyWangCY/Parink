import { type ChangeEvent, type RefObject, useState } from 'react';
import { CheckCircle2, LoaderCircle, Save, Sparkles, Upload, XCircle } from '../icons';
import { Switch } from '../Switch';
import { StatusLight } from '../StatusLight';
import { auditExternalCard, auditExternalWorldbook } from '../../lib/workbenchAudit';
import { splitKeys } from '../../lib/worldbook';
import type { WorkbenchExternalDraft, WorkbenchTrialResult } from '../../types';
import { TrialResultCard } from './CardStepPanels';

export function ExternalSourcePanel({
  kind,
  name,
  source,
  draft,
  selected,
  trialResult,
  busy,
  fileRef,
  onNameChange,
  onSourceChange,
  onToggleEntry,
  onPatchEntry,
  onImportFile,
  onGenerate,
  onTrial,
  onSave,
}: {
  kind: 'worldbook' | 'card';
  name: string;
  source: string;
  draft: WorkbenchExternalDraft | null;
  selected: boolean[];
  trialResult?: WorkbenchTrialResult | null;
  busy: string;
  fileRef: RefObject<HTMLInputElement | null>;
  onNameChange: (v: string) => void;
  onSourceChange: (v: string) => void;
  onToggleEntry: (index: number, checked: boolean) => void;
  onPatchEntry: (index: number, patch: Partial<WorkbenchExternalDraft['entries'][number]>) => void;
  onImportFile: (e: ChangeEvent<HTMLInputElement>) => void;
  onGenerate: () => void;
  onTrial?: () => void;
  onSave: () => void;
}) {
  const [editingIdx, setEditingIdx] = useState<number | null>(null);
  const isCard = kind === 'card';
  const cardData = (draft?.cardRaw as { data?: Record<string, unknown> } | null | undefined)?.data;
  const adoptedEntries = draft ? draft.entries.filter((_, idx) => selected[idx] !== false) : [];
  const audits = draft
    ? isCard
      ? auditExternalCard(draft.cardRaw, adoptedEntries)
      : auditExternalWorldbook(adoptedEntries)
    : [];

  return (
    <>
      <input
        ref={fileRef}
        type="file"
        accept=".txt,.md,.json,text/plain,text/markdown,application/json"
        style={{ display: 'none' }}
        onChange={onImportFile}
      />
      <section className="workbench-panel">
        <header>
          <h3>从外部素材新建{isCard ? '角色卡' : '世界书'}</h3>
          <button type="button" className="secondary" disabled={Boolean(busy)} onClick={() => fileRef.current?.click()}>
            <Upload size={14} />
            导入文件
          </button>
        </header>
        <div className="form-grid" style={{ gap: 10 }}>
          <label>
            名称
            <input
              value={name}
              onChange={(e) => onNameChange(e.target.value)}
              placeholder={isCard ? '输入角色卡名称' : '输入世界书名称'}
            />
          </label>
          <label>
            粘贴素材
            <textarea
              className="workbench-editor"
              rows={7}
              value={source}
              onChange={(e) => onSourceChange(e.target.value)}
              placeholder="粘贴素材，或点击右上角导入文件"
            />
          </label>
        </div>
        <div className="section-actions" style={{ marginTop: 10 }}>
          <button type="button" className="primary" disabled={Boolean(busy) || !name.trim()} onClick={onGenerate}>
            {busy === 'external_create' ? <LoaderCircle size={14} className="spin" /> : <Sparkles size={14} />}
            生成预览
          </button>
        </div>
      </section>
      {draft && (
        <section className="workbench-panel">
          <header>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
              <h3>生成预览：{draft.name}</h3>
              {draft.webUsed && <span className="pill">已联网</span>}
              {draft.usedSkills && draft.usedSkills.length > 0 && (
                <span className="pill">Skill: {draft.usedSkills.join(', ')}</span>
              )}
            </div>
            <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
              {isCard && onTrial && (
                <button type="button" className="secondary" disabled={Boolean(busy)} onClick={onTrial}>
                  {busy === 'trial' ? <LoaderCircle size={14} className="spin" /> : <Sparkles size={14} />}
                  试跑 1 轮
                </button>
              )}
              <button
                type="button"
                className="primary"
                disabled={Boolean(busy) || (!isCard && adoptedEntries.length === 0)}
                onClick={onSave}
              >
                {busy === 'external_save' ? <LoaderCircle size={14} className="spin" /> : <Save size={14} />}
                保存{draft.entries.length > 0 ? `（${adoptedEntries.length}/${draft.entries.length} 条）` : ''}
              </button>
            </div>
          </header>
          {isCard && trialResult && <TrialResultCard result={trialResult} />}
          {audits.length > 0 && (
            <div className="workbench-audit-strip" aria-label="程序自动体检">
              {audits.map((item) => (
                <span key={item.id} className={`audit-pill ${item.status}`} title={item.detail ?? item.label}>
                  {item.status === 'pass' ? <CheckCircle2 size={12} /> : <XCircle size={12} />}
                  {item.label}
                </span>
              ))}
            </div>
          )}
          {draft.analysis && <pre className="workbench-analysis-box">{draft.analysis}</pre>}
          {isCard && cardData && (
            <div className="sheet-plan-list" style={{ marginBottom: 10 }}>
              <article>
                <strong>{String(cardData.name ?? draft.name)}</strong>
                {Boolean(cardData.description) && <p>{String(cardData.description)}</p>}
                {Boolean(cardData.first_mes) && <small>开场白：{String(cardData.first_mes).slice(0, 140)}</small>}
              </article>
            </div>
          )}
          {draft.entries.length > 0 && (
            <div className="sheet-plan-list">
              {draft.entries.map((entry, idx) => {
                const kept = selected[idx] !== false;
                const isEditing = editingIdx === idx;
                return (
                  <article key={`${entry.id ?? idx}-${entry.comment}`} style={kept ? undefined : { opacity: 0.48 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                      <Switch
                        label={`采纳 ${entry.comment}`}
                        checked={kept}
                        onChange={(checked) => onToggleEntry(idx, checked)}
                      />
                      <StatusLight iconOnly light={entry.constant ? 'blue' : 'green'} />
                      <strong
                        style={{
                          flex: 1,
                          minWidth: 0,
                          overflow: 'hidden',
                          textOverflow: 'ellipsis',
                          whiteSpace: 'nowrap',
                        }}
                      >
                        {entry.comment}
                      </strong>
                      <button type="button" className="text-button" onClick={() => setEditingIdx(isEditing ? null : idx)}>
                        {isEditing ? '收起' : '微调'}
                      </button>
                    </div>
                    <small className="muted" style={{ display: 'block', marginTop: 4 }}>
                      {entry.constant
                        ? '常驻'
                        : `${entry.keys.join(', ') || '无主关键词'}${entry.selective && entry.secondaryKeys.length ? ` ＋ 次词：${entry.secondaryKeys.join(', ')}` : ''}`}
                    </small>
                    {isEditing ? (
                      <div className="form-grid" style={{ gap: 6, marginTop: 8 }}>
                        {!entry.constant && (
                          <label>
                            主关键词
                            <input
                              value={entry.keys.join(', ')}
                              onChange={(e) => onPatchEntry(idx, { keys: splitKeys(e.target.value) })}
                            />
                          </label>
                        )}
                        {!entry.constant && (
                          <label>
                            次关键词（逗号分隔，填后自动启用防误触）
                            <input
                              value={entry.secondaryKeys.join(', ')}
                              onChange={(e) => {
                                const nextSec = splitKeys(e.target.value);
                                onPatchEntry(idx, { secondaryKeys: nextSec, selective: nextSec.length > 0 });
                              }}
                            />
                          </label>
                        )}
                        <label>
                          条目正文
                          <textarea
                            rows={3}
                            value={entry.content}
                            onChange={(e) => onPatchEntry(idx, { content: e.target.value })}
                          />
                        </label>
                      </div>
                    ) : (
                      <p style={{ marginTop: 4 }}>{entry.content}</p>
                    )}
                  </article>
                );
              })}
            </div>
          )}
        </section>
      )}
    </>
  );
}
