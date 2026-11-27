import { useState } from 'react';
import { ChevronLeft, ChevronRight, Database, Plus, RefreshCw, Trash2 } from '../icons';
import type { Sheet, SheetExport, SheetListEntry, TableData } from '../../types';
import { describeColumn, summarizeEntry } from '../../lib/sheets';
import { rowLight, sheetLightState, shortLightLabel, toggleRowLight, toggleSheetLight } from '../../lib/sheetLights';
import { StatusLight } from '../StatusLight';
import { Segmented } from '../Segmented';
import { SheetRefillDialog } from '../SheetRefillDialog';

export function SheetsPanel({
  list,
  detail,
  selected,
  chatId,
  tableData,
  onImport,
  onChoose,
  onBack,
  onLight,
  onFrequency,
  onDelete,
  onRefreshData,
}: {
  list: SheetListEntry[];
  detail: Sheet[];
  selected: string;
  chatId: string | null;
  tableData: TableData;
  onImport: () => void;
  onChoose: (name: string, activate: boolean) => void;
  onBack: () => void;
  onLight: (sheet: Sheet, exportConfig: SheetExport) => Promise<void>;
  onFrequency: (sheet: Sheet, frequency: number) => Promise<void>;
  onDelete: (name: string) => void;
  onRefreshData: () => Promise<void>;
}) {
  const [refillSheet, setRefillSheet] = useState<Sheet | null>(null);
  const selectedActive = list.some((item) => item.name === selected && item.active);

  // 未点击任何模板时，仅展示模板列表（不直接展开默认表格内部子表）
  if (!selected) {
    return (
      <section className="settings-section sheets-workspace">
        <div className="toolbar-row">
          <button type="button" className="primary" onClick={onImport}><Plus size={15} />导入表格模板</button>
          {chatId && <button type="button" className="secondary" onClick={() => void onRefreshData()}><RefreshCw size={15} />刷新当前对话数据</button>}
        </div>
        {list.length === 0 ? (
          <div className="empty-state"><Database size={30} /><p>暂无表格模板，可导入自定义 JSON 模板。</p></div>
        ) : (
          <div className="model-overview-list">
            {list.map((item) => (
              <div key={item.name} className="sheet-template-row">
                <button type="button" className="sheet-template-main" onClick={() => onChoose(item.name, false)}>
                  <div className="model-overview-title">
                    <strong>{item.name}</strong>
                    {item.active && <span className="pill">启用中</span>}
                  </div>
                  <small>{summarizeEntry(item)}</small>
                </button>
                <div className="sheet-template-actions">
                  {!item.active && (
                    <button type="button" className="tiny" onClick={() => onChoose(item.name, true)}>启用</button>
                  )}
                  <button type="button" className="icon-button" aria-label={`删除 ${item.name}`} onClick={() => onDelete(item.name)}><Trash2 size={14} /></button>
                  <ChevronRight size={16} className="muted" />
                </div>
              </div>
            ))}
          </div>
        )}
      </section>
    );
  }

  return (
    <section className="settings-section sheets-workspace">
      <div className="models-subbar">
        <button type="button" className="secondary" onClick={onBack}><ChevronLeft size={15} />返回模板列表</button>
        <strong>{selected}</strong>
        {selectedActive ? <span className="pill">启用中</span> : (
          <button type="button" className="tiny" onClick={() => onChoose(selected, true)}>设为当前启用</button>
        )}
        {chatId && <button type="button" className="secondary" style={{ marginLeft: 'auto' }} onClick={() => void onRefreshData()}><RefreshCw size={14} />刷新数据</button>}
      </div>
      <div className="sheet-editor">
        {detail.length === 0 ? (
          <div className="empty-state"><Database size={32} /><h3>该模板暂无子表</h3></div>
        ) : detail.map((sheet) => {
          const rows = chatId ? tableData[sheet.schema?.table ?? ''] ?? [] : [];
          const light = sheetLightState(sheet, rows);
          const freqValue = sheet.frequency && sheet.frequency > 0 ? sheet.frequency : '';
          return (
            <article key={sheet.name} className="sheet-card">
              <header>
                <div>
                  <h3>{sheet.name}</h3>
                  <p>{sheet.schema?.table} · {sheet.schema?.columns.length ?? 0} 列{sheet.schema?.maxRows ? ` · 最多 ${sheet.schema.maxRows} 行` : ''}{sheet.frequency && sheet.frequency > 0 ? ` · 每 ${sheet.frequency} 层` : ''}</p>
                </div>
                <div className="sheet-card-actions">
                  {chatId && selectedActive && <button className="text-button" onClick={() => setRefillSheet(sheet)}><RefreshCw size={13} />重填此表</button>}
                  <StatusLight light={light.light} label={shortLightLabel(light.light)} />
                </div>
              </header>
              <details className="sql-details">
                <summary>查看建表结构（DDL）与字段说明</summary>
                <pre className="ddl-block">{sheet.ddl}</pre>
                {sheet.schema && sheet.schema.columns.length > 0 && (
                  <div className="sheet-column-list">
                    {sheet.schema.columns.map((column) => <p key={column.name} className="muted">{describeColumn(column)}</p>)}
                  </div>
                )}
              </details>
              {sheet.note && <p className="muted">{sheet.note}</p>}
              {chatId && <TablePreview data={rows} sheet={sheet} onLight={(next) => void onLight(sheet, next)} />}
              <footer className="sheet-card-footer">
                {light.light !== 'off' && (
                  <label className="sheet-footer-field">
                    <span>注入方式</span>
                    <Segmented
                      compact
                      value={light.light === 'blue' ? 'blue' : 'green'}
                      ariaLabel={`${sheet.name} 注入方式`}
                      onChange={(val) => {
                        if ((val === 'blue' && light.light !== 'blue') || (val === 'green' && light.light !== 'green')) {
                          void onLight(sheet, toggleSheetLight(sheet));
                        }
                      }}
                      options={[
                        { value: 'blue', label: '常驻（蓝灯）' },
                        { value: 'green', label: '触发（绿灯）' },
                      ]}
                    />
                  </label>
                )}
                <label className="sheet-footer-field">
                  <span>更新频率（层）</span>
                  <input
                    type="number"
                    min="1"
                    max="100"
                    style={{ width: 92 }}
                    value={freqValue}
                    placeholder={sheet.periodic ? '跟随卡周期' : '每层(1)'}
                    aria-label={`${sheet.name} 更新频率`}
                    onChange={(event) => {
                      const raw = event.target.value;
                      const next = raw === '' ? 0 : Math.max(0, Math.min(100, Math.trunc(Number(raw) || 0)));
                      void onFrequency(sheet, next);
                    }}
                  />
                </label>
              </footer>
            </article>
          );
        })}
      </div>
      {refillSheet && chatId && (
        <SheetRefillDialog
          chatId={chatId}
          sheet={refillSheet}
          rows={tableData[refillSheet.schema?.table ?? refillSheet.name] ?? []}
          onClose={() => setRefillSheet(null)}
          onSaved={() => { void onRefreshData(); }}
        />
      )}
    </section>
  );
}

function TablePreview({ sheet, data, onLight }: {
  sheet: Sheet;
  data: Record<string, string>[];
  onLight: (exportConfig: SheetExport) => void;
}) {
  const columns = sheet.schema?.columns ?? [];
  if (!columns.length) return null;
  const enabled = sheetLightState(sheet, data).light !== 'off';
  const titleCol = columns.find((c) => c.name !== 'row_id') ?? columns[0];
  return (
    <div className="sheet-preview-grid">
      {data.length === 0 ? (
        <div className="sheet-empty-card">当前对话暂无数据</div>
      ) : data.map((row, index) => {
        const light = enabled ? rowLight(sheet, row) : 'off';
        const next = toggleRowLight(sheet, data, index);
        const cardTitle = (titleCol ? row[titleCol.name] : '') || `记录 #${row.row_id ?? index + 1}`;
        return (
          <article key={index} className="sheet-row-card">
            <header className="sheet-row-head">
              <strong className="sheet-row-title">{cardTitle}</strong>
              <span className="sheet-row-meta">
                <span className="sheet-row-id">#{row.row_id ?? index + 1}</span>
                <StatusLight
                  compact
                  light={light}
                  onClick={next ? () => onLight(next) : undefined}
                  title={next ? `点击把第 ${index + 1} 行切换为${light === 'blue' ? '关键词触发' : '常驻'}` : '该表不进入世界书'}
                />
              </span>
            </header>
            <div className="sheet-row-fields">
              {columns.filter((c) => c.name !== 'row_id').map((column) => (
                <div key={column.name} className="sheet-field-item readonly">
                  <span className="sheet-field-label">{column.label}</span>
                  <span className="sheet-field-val">{row[column.name] ?? <span className="null">空</span>}</span>
                </div>
              ))}
            </div>
          </article>
        );
      })}
    </div>
  );
}
