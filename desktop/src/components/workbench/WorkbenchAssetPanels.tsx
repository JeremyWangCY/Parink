import type { ChangeEvent, ReactNode, RefObject } from 'react';
import { CheckCircle2, Globe, Plus, Trash2, X, XCircle } from '../icons';
import { Select } from '../Select';
import { Switch } from '../Switch';
import { uia, UIA_IDS } from '../../lib/uia';
import type {
  CardSummary,
  PresetListEntry,
  PresetWorkbenchState,
  SheetListEntry,
  SheetWorkbenchDraft,
  WorkbenchExternalDraft,
  WorldbookSummary,
  WorldbookWorkbenchState,
} from '../../types';
import { ExternalSourcePanel } from './ExternalSourcePanel';

export interface WbPresetOption {
  id: string;
  name: string;
  builtin?: boolean;
}

export function WorkbenchSharedControls({
  wbPresetId,
  onWbPresetChange,
  allWbPresets,
  activeWbPreset,
  onDeleteCustomWbPreset,
  webSearch,
  onWebSearchChange,
  request,
  onRequestChange,
  newWbPresetName,
  onNewWbPresetNameChange,
  onSaveCustomWbPreset,
}: {
  wbPresetId: string;
  onWbPresetChange: (value: string) => void;
  allWbPresets: WbPresetOption[];
  activeWbPreset: WbPresetOption;
  onDeleteCustomWbPreset: () => void;
  webSearch: boolean;
  onWebSearchChange: (value: boolean) => void;
  request: string;
  onRequestChange: (value: string) => void;
  newWbPresetName: string;
  onNewWbPresetNameChange: (value: string) => void;
  onSaveCustomWbPreset: () => void;
}) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
      <div style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
        <div style={{ flex: 1, minWidth: 0 }}>
          <Select
            value={wbPresetId}
            onChange={onWbPresetChange}
            ariaLabel="改造预设"
            options={allWbPresets.map((p) => ({ value: p.id, label: p.name }))}
          />
        </div>
        {!activeWbPreset.builtin && (
          <button type="button" className="icon-button" title="删除自定义改造预设" onClick={onDeleteCustomWbPreset}>
            <Trash2 size={14} />
          </button>
        )}
      </div>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', fontSize: 'var(--fs-help)' }}>
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
          <Globe size={14} />
          联网检索
        </span>
        <Switch label="联网检索" checked={webSearch} onChange={onWebSearchChange} />
      </div>
      <label className="workbench-request">
        <span>额外要求</span>
        <textarea
          {...uia(UIA_IDS.workbench.request, '额外要求')}
          rows={3}
          value={request}
          onChange={(event) => onRequestChange(event.target.value)}
          placeholder="粘贴素材或补充要求"
        />
      </label>
      <div style={{ display: 'flex', gap: 6 }}>
        <input
          value={newWbPresetName}
          onChange={(e) => onNewWbPresetNameChange(e.target.value)}
          placeholder="存为新改造预设名"
          style={{ flex: 1, minWidth: 0 }}
        />
        <button type="button" className="secondary" onClick={onSaveCustomWbPreset}>
          <Plus size={13} />
          存预设
        </button>
      </div>
    </div>
  );
}

export function PresetWorkbenchBody({
  presetName,
  onPresetNameChange,
  presets,
  presetState,
  onSavePreset,
  onChangePresetState,
  sharedExtraControls,
}: {
  presetName: string;
  onPresetNameChange: (value: string) => void;
  presets: PresetListEntry[];
  presetState: PresetWorkbenchState | null;
  onSavePreset: (profile: PresetWorkbenchState['profile']) => void;
  onChangePresetState: (next: PresetWorkbenchState) => void;
  sharedExtraControls: ReactNode;
}) {
  return (
    <div className="workbench-body">
      <aside className="workbench-rail">
        <Select
          value={presetName}
          onChange={onPresetNameChange}
          ariaLabel="选择预设"
          options={
            presets.length
              ? presets.map((p) => ({ value: p.name, label: p.active ? `${p.name}（当前）` : p.name }))
              : [{ value: '', label: '暂无预设' }]
          }
        />
        {presetState && (
          <article className="inventory-card">
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <strong>启用改造叠加</strong>
              <Switch
                checked={presetState.profile.enabled}
                onChange={(enabled) => onSavePreset({ ...presetState.profile, enabled })}
              />
            </div>
            <div>
              {presetState.promptsCount} 提示词条目 · {presetState.regexCount} 正则
            </div>
            <small>
              {presetState.oldTags.length ? `旧标签：${presetState.oldTags.join(' / ')}` : '无旧核心标签残留'}
            </small>
          </article>
        )}
        {sharedExtraControls}
      </aside>
      <main className="workbench-main">
        {!presetState ? (
          <div className="empty-state">
            <h3>暂无预设</h3>
          </div>
        ) : (
          <>
            {presetState.profile.review.length > 0 && (
              <div className={`review-banner ${presetState.profile.review.every((r) => r.pass) ? 'pass' : 'fail'}`}>
                {presetState.profile.review.every((r) => r.pass) ? (
                  <CheckCircle2 size={16} />
                ) : (
                  <XCircle size={16} />
                )}
                <span>
                  {presetState.profile.review.filter((r) => r.pass).length}/{presetState.profile.review.length} 项通过
                </span>
              </div>
            )}
            <section className="workbench-panel">
              <h3>结构分析</h3>
              <textarea
                className="workbench-editor"
                rows={6}
                value={presetState.profile.analysis}
                onChange={(e) =>
                  onChangePresetState({ ...presetState, profile: { ...presetState.profile, analysis: e.target.value } })
                }
                placeholder="点击「一键改造预设」自动生成分析与叠加方案。"
              />
            </section>
            <section className="workbench-panel">
              <h3>提示词改动（{presetState.profile.promptEdits.length}）</h3>
              {presetState.profile.promptEdits.length === 0 ? (
                <p className="muted">暂无提示词改动</p>
              ) : (
                <div className="sheet-plan-list">
                  {presetState.profile.promptEdits.map((item, idx) => (
                    <article key={idx}>
                      <strong>
                        {String(item.action ?? 'keep')} · {String(item.identifier ?? '')}
                      </strong>
                      {Boolean(item.reason) && <p>{String(item.reason)}</p>}
                    </article>
                  ))}
                </div>
              )}
            </section>
            <section className="workbench-panel">
              <h3>正则改动（{presetState.profile.regexEdits.length}）</h3>
              {presetState.profile.regexEdits.length === 0 ? (
                <p className="muted">暂无正则改动</p>
              ) : (
                <div className="sheet-plan-list">
                  {presetState.profile.regexEdits.map((item, idx) => (
                    <article key={idx}>
                      <strong>
                        {String(item.action ?? 'keep')} · #{String(item.index ?? idx)}
                      </strong>
                      {Boolean(item.reason) && <p>{String(item.reason)}</p>}
                    </article>
                  ))}
                </div>
              )}
            </section>
          </>
        )}
      </main>
    </div>
  );
}

export function WorldbookWorkbenchBody({
  bookName,
  onSelectBook,
  worldbooks,
  isNewBook,
  bookState,
  onSaveBook,
  onChangeBookState,
  sharedExtraControls,
  extName,
  extSource,
  extDraft,
  extSelected,
  busy,
  extFileRef,
  onExtNameChange,
  onExtSourceChange,
  onToggleEntry,
  onPatchEntry,
  onImportFile,
  onGenerateExternal,
  onSaveExternal,
}: {
  bookName: string;
  onSelectBook: (val: string) => void;
  worldbooks: WorldbookSummary[];
  isNewBook: boolean;
  bookState: WorldbookWorkbenchState | null;
  onSaveBook: (profile: WorldbookWorkbenchState['profile']) => void;
  onChangeBookState: (next: WorldbookWorkbenchState) => void;
  sharedExtraControls: ReactNode;
  extName: string;
  extSource: string;
  extDraft: WorkbenchExternalDraft | null;
  extSelected: boolean[];
  busy: string;
  extFileRef: RefObject<HTMLInputElement | null>;
  onExtNameChange: (v: string) => void;
  onExtSourceChange: (v: string) => void;
  onToggleEntry: (index: number, checked: boolean) => void;
  onPatchEntry: (index: number, patch: Partial<WorkbenchExternalDraft['entries'][number]>) => void;
  onImportFile: (e: ChangeEvent<HTMLInputElement>) => void;
  onGenerateExternal: () => void;
  onSaveExternal: () => void;
}) {
  return (
    <div className="workbench-body">
      <aside className="workbench-rail">
        <Select
          value={bookName}
          onChange={onSelectBook}
          ariaLabel="选择世界书"
          options={[
            { value: '__new__', label: '＋ 从外部素材新建世界书' },
            ...worldbooks.map((w) => ({ value: w.name, label: `${w.name}（${w.entries}）` })),
          ]}
        />
        {!isNewBook && bookState && (
          <article className="inventory-card">
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <strong>启用改造叠加</strong>
              <Switch
                checked={bookState.profile.enabled}
                onChange={(enabled) => onSaveBook({ ...bookState.profile, enabled })}
              />
            </div>
            <div>
              {bookState.entriesCount} 条目 · {bookState.constantCount} 常驻
            </div>
            <small>{bookState.oldTags.length ? `旧标签：${bookState.oldTags.join(' / ')}` : '无旧核心标签残留'}</small>
          </article>
        )}
        {sharedExtraControls}
      </aside>
      <main className="workbench-main">
        {isNewBook ? (
          <ExternalSourcePanel
            kind="worldbook"
            name={extName}
            source={extSource}
            draft={extDraft}
            selected={extSelected}
            busy={busy}
            fileRef={extFileRef}
            onNameChange={onExtNameChange}
            onSourceChange={onExtSourceChange}
            onToggleEntry={onToggleEntry}
            onPatchEntry={onPatchEntry}
            onImportFile={onImportFile}
            onGenerate={onGenerateExternal}
            onSave={onSaveExternal}
          />
        ) : !bookState ? (
          <div className="empty-state">
            <h3>暂无独立世界书</h3>
          </div>
        ) : (
          <>
            {bookState.profile.review.length > 0 && (
              <div className={`review-banner ${bookState.profile.review.every((r) => r.pass) ? 'pass' : 'fail'}`}>
                {bookState.profile.review.every((r) => r.pass) ? (
                  <CheckCircle2 size={16} />
                ) : (
                  <XCircle size={16} />
                )}
                <span>
                  {bookState.profile.review.filter((r) => r.pass).length}/{bookState.profile.review.length} 项通过
                </span>
              </div>
            )}
            <section className="workbench-panel">
              <h3>结构分析</h3>
              <textarea
                className="workbench-editor"
                rows={6}
                value={bookState.profile.analysis}
                onChange={(e) =>
                  onChangeBookState({ ...bookState, profile: { ...bookState.profile, analysis: e.target.value } })
                }
                placeholder="点击「一键改造世界书」自动生成分析与叠加方案。"
              />
            </section>
            <section className="workbench-panel">
              <h3>条目改动（{bookState.profile.bookEdits.length}）</h3>
              {bookState.profile.bookEdits.length === 0 ? (
                <p className="muted">暂无条目改动</p>
              ) : (
                <div className="sheet-plan-list">
                  {bookState.profile.bookEdits.map((item, idx) => (
                    <article key={idx}>
                      <strong>
                        {String(item.action ?? 'keep')} · {String(item.comment ?? `#${item.index ?? idx}`)}
                      </strong>
                      {Boolean(item.reason) && <p>{String(item.reason)}</p>}
                    </article>
                  ))}
                </div>
              )}
            </section>
          </>
        )}
      </main>
    </div>
  );
}

export function SheetWorkbenchBody({
  lastError,
  onClearError,
  sheetName,
  onSheetNameChange,
  sheetTemplates,
  sheetRefCardId,
  onSheetRefCardChange,
  cards,
  sheetRefBookName,
  onSheetRefBookChange,
  worldbooks,
  sharedExtraControls,
  sheetDraft,
  sheetSaveName,
  onSheetSaveNameChange,
}: {
  lastError: string;
  onClearError: () => void;
  sheetName: string;
  onSheetNameChange: (value: string) => void;
  sheetTemplates: SheetListEntry[];
  sheetRefCardId: string;
  onSheetRefCardChange: (value: string) => void;
  cards: CardSummary[];
  sheetRefBookName: string;
  onSheetRefBookChange: (value: string) => void;
  worldbooks: WorldbookSummary[];
  sharedExtraControls: ReactNode;
  sheetDraft: SheetWorkbenchDraft | null;
  sheetSaveName: string;
  onSheetSaveNameChange: (value: string) => void;
}) {
  return (
    <div className="workbench-body">
      {lastError && (
        <div className="workbench-error" role="alert">
          <XCircle size={15} />
          <div>
            <strong>表格定制失败</strong>
            <p>{lastError}</p>
          </div>
          <button className="icon-button" onClick={onClearError}>
            <X size={15} />
          </button>
        </div>
      )}
      <aside className="workbench-rail">
        <label style={{ display: 'flex', flexDirection: 'column', gap: 4, fontSize: 'var(--fs-help)' }}>
          <span>基础表格模板</span>
          <Select
            value={sheetName}
            onChange={onSheetNameChange}
            ariaLabel="选择基础表格模板"
            options={[
              { value: '__new__', label: '＋ 新建定制表格（基于默认）' },
              ...sheetTemplates.map((s) => ({
                value: s.name,
                label: `${s.name}${s.active ? '（当前）' : ''} · ${s.sheets}表`,
              })),
            ]}
          />
        </label>
        <label style={{ display: 'flex', flexDirection: 'column', gap: 4, fontSize: 'var(--fs-help)' }}>
          <span>参考角色卡（可选）</span>
          <Select
            value={sheetRefCardId}
            onChange={onSheetRefCardChange}
            ariaLabel="参考角色卡"
            options={[{ value: '', label: '不引用角色卡' }, ...cards.map((c) => ({ value: c.id, label: c.name }))]}
          />
        </label>
        <label style={{ display: 'flex', flexDirection: 'column', gap: 4, fontSize: 'var(--fs-help)' }}>
          <span>参考世界书（可选）</span>
          <Select
            value={sheetRefBookName}
            onChange={onSheetRefBookChange}
            ariaLabel="参考世界书"
            options={[
              { value: '', label: '不引用世界书' },
              ...worldbooks.map((w) => ({ value: w.name, label: `${w.name}（${w.entries}条）` })),
            ]}
          />
        </label>
        {sharedExtraControls}
      </aside>
      <main className="workbench-main">
        {!sheetDraft ? (
          <div className="empty-state">
            <h3>表格工作台</h3>
            <p>选择基础表格模板，按需挂接参考角色卡或世界书，点击顶部「一键定制表格」生成专属记录表。</p>
          </div>
        ) : (
          <section className="workbench-panel">
            <header>
              <div>
                <h3>定制结果 · {sheetDraft.sheets.length} 张表</h3>
                <label style={{ display: 'inline-flex', alignItems: 'center', gap: 8, marginTop: 6, fontSize: 'var(--fs-help)' }}>
                  <span>保存为模板名</span>
                  <input value={sheetSaveName} onChange={(e) => onSheetSaveNameChange(e.target.value)} placeholder="模板名称" />
                </label>
              </div>
            </header>
            {sheetDraft.analysis && <pre className="workbench-analysis-box">{sheetDraft.analysis}</pre>}
            <div className="sheet-plan-list">
              {sheetDraft.sheets.map((s, idx) => (
                <article key={`${s.name}-${idx}`}>
                  <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                    <strong>{s.name}</strong>
                    <small className="muted">
                      {s.periodic ? '定期纪要' : '每轮更新'}
                      {s.keyed ? ' · 按行触发' : ''}
                    </small>
                  </div>
                  <pre style={{ fontSize: 'var(--fs-help)', whiteSpace: 'pre-wrap', margin: '6px 0' }}>{s.ddl}</pre>
                  {s.note && <p style={{ fontSize: 'var(--fs-help)' }}>{s.note}</p>}
                </article>
              ))}
            </div>
          </section>
        )}
      </main>
    </div>
  );
}
