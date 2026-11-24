import { useEffect, useState } from 'react';
import {
  Activity, BookOpen, Braces, Database, Dices, FileText, Pencil, RefreshCw, Save, Search, X,
} from './icons';
import { api } from '../lib/api';
import { formatCostUsd, stageColor, stageLabel, summarizeUsage } from '../lib/usage';
import type {
  CharacterCard, ChatSummary, DiceCheck, GenerationEvent, Message, PromptPreview, Sheet, SheetExport, TableData, UsageSummary, WorldBookPreviewEntry,
} from '../types';
import { rowLight, sheetLightState, shortLightLabel, toggleRowLight, toggleSheetLight } from '../lib/sheetLights';
import { attrTierLabel, formatAttrPairs, parseAttrPairs, parseBaseAttributes, parsePairField } from '../lib/sheetAttributes';
import { StatusLight } from './StatusLight';
import { Chips } from './Chips';
import { Switch } from './Switch';
import { SheetRefillDialog } from './SheetRefillDialog';
import { useConfirm } from './ConfirmDialog';
import { VariableEditor } from './VariableEditor';
import { uia, UIA_IDS } from '../lib/uia';

interface Props {
  chat: ChatSummary | null;
  card: CharacterCard | null;
  messages: Message[];
  generation: GenerationEvent | null;
  profileId?: string;
  onSaveVariables: (messageId: number, variables: string | null) => Promise<void>;
  onOpenCardStudio: () => void;
  onOpenWorldbooks: () => void;
  onCardUpdated?: () => Promise<void> | void;
  onFillDraft?: (text: string) => void;
  dialogView?: DialogView | null;
  onCloseDialog?: () => void;
}

type Tab = 'state' | 'table' | 'prompt' | 'card' | 'run';
type DialogView = 'prompt' | 'card' | 'run';

const DIALOG_TITLES: Record<DialogView, string> = {
  prompt: '最终提示词',
  card: '卡片设置',
  run: '运行与用量',
};

type WorldBookFilter = 'all' | 'active' | 'inactive' | 'disabled';

export function Inspector({ chat, card, messages, generation, profileId, onSaveVariables, onOpenCardStudio, onOpenWorldbooks, onCardUpdated, onFillDraft, dialogView = null, onCloseDialog }: Props) {
  // 宿主可能没有 ConfirmProvider（例如局部渲染或测试），此时退回原生 confirm。
  let confirm: ReturnType<typeof useConfirm> | null = null;
  try { confirm = useConfirm(); } catch { confirm = null; }
  const [tab, setTab] = useState<Tab>('state');
  const last = messages.at(-1);
  const [variables, setVariables] = useState('');
  const [notice, setNotice] = useState('');
  const [settling, setSettling] = useState(false);
  const [tables, setTables] = useState<Sheet[]>([]);
  const [activeTable, setActiveTable] = useState<string>('__all__');
  const [sheetTemplate, setSheetTemplate] = useState('');
  const [tableData, setTableData] = useState<TableData>({});
  const [sheetQuery, setSheetQuery] = useState('');
  const [sheetDesc, setSheetDesc] = useState(false);
  const [rollResults, setRollResults] = useState<Record<string, DiceCheck>>({});
  const [rollingKey, setRollingKey] = useState('');
  const [editingTable, setEditingTable] = useState<string | null>(null);
  const [tableSnapshot, setTableSnapshot] = useState<TableData | null>(null);
  const [refillSheet, setRefillSheet] = useState<Sheet | null>(null);
  const [sql, setSql] = useState('');
  const [tableNotice, setTableNotice] = useState('');
  const [preview, setPreview] = useState<PromptPreview | null>(null);
  const [promptNotice, setPromptNotice] = useState('');
  const [wbFilter, setWbFilter] = useState<WorldBookFilter>('all');
  const [wbQuery, setWbQuery] = useState('');
  const [usage, setUsage] = useState<UsageSummary | null>(null);

  useEffect(() => { if (dialogView) setTab(dialogView); }, [dialogView]);

  useEffect(() => { setVariables(last?.variables ?? '{\n  \n}'); setNotice(''); }, [last?.id, last?.variables]);
  useEffect(() => { setRefillSheet(null); }, [chat?.id]);
  useEffect(() => {
    if (!chat) { setTables([]); setSheetTemplate(''); setTableData({}); setPreview(null); return; }
    if (tab !== 'table') return;
    let alive = true;
    void Promise.all([api.listSheets(), api.getTableData(chat.id)]).then(async ([list, data]) => {
      if (!alive) return;
      const active = list.find((item) => item.active);
      if (active) {
        setSheetTemplate(active.name);
        const detail = await api.sheetDetail(active.name);
        if (alive) setTables(detail);
      } else {
        setSheetTemplate('');
        setTables([]);
      }
      if (alive) { setTableData(data); setTableNotice(''); }
    }).catch((reason) => { if (alive) setTableNotice(String(reason)); });
    return () => { alive = false; };
  }, [tab, chat?.id, messages]);
  useEffect(() => {
    if (!chat || tab !== 'prompt') return;
    void api.previewPrompt(chat.id).then(setPreview).catch((reason) => setPromptNotice(String(reason)));
  }, [tab, chat?.id, messages]);
  useEffect(() => {
    if (!chat || tab !== 'run') return;
    void api.usageStats(chat.id).then(setUsage).catch(() => setUsage(null));
  }, [tab, chat?.id, messages]);

  const settle = async () => {
    if (!chat) return;
    setSettling(true); setNotice('模型正在按 MVU 规则结算…');
    try {
      let chosenId = profileId?.trim() ?? '';
      if (!chosenId) {
        const profiles = await api.listProfiles();
        chosenId = profiles[0]?.id ?? '';
      }
      if (!chosenId) throw new Error('请先在设置中心添加模型配置');
      const result = await api.settleVariables(chat.id, chosenId);
      setVariables(JSON.stringify({ stat: result.stat }, null, 2));
      setNotice(result.changes ? `结算完成：${result.changes}` : '结算完成，变量无变化');
    } catch (reason) { setNotice(String(reason)); }
    finally { setSettling(false); }
  };
  const startTableEdit = (key: string) => {
    setTableSnapshot(JSON.parse(JSON.stringify(tableData)) as TableData);
    setEditingTable(key);
  };
  const cancelTableEdit = () => {
    if (tableSnapshot) setTableData(tableSnapshot);
    setTableSnapshot(null);
    setEditingTable(null);
  };
  const commitTableEdit = async (sheetName: string) => {
    if (!chat) return;
    const ok = confirm
      ? await confirm({
        title: `保存「${sheetName}」修改`,
        message: '确认把这张表的改动写入当前对话？写入后模型下一轮就会读到新内容。',
        confirmLabel: '确认保存',
      })
      : (typeof window !== 'undefined' && typeof window.confirm === 'function'
        ? window.confirm(`确认保存「${sheetName}」的修改？`)
        : true);
    if (!ok) return;
    try {
      await api.saveTableData(chat.id, tableData);
      setTableNotice(`已保存「${sheetName}」`);
      setTableSnapshot(null);
      setEditingTable(null);
    } catch (reason) { setTableNotice(String(reason)); }
  };
  const runSql = async () => {
    if (!chat || !sql.trim()) return;
    try {
      const result = await api.runTableSql(chat.id, sql);
      setTableData(result.data); setSql('');
      setTableNotice(result.failures.length ? result.failures.join('\n') : `已执行 ${result.changed} 条 SQL`);
    } catch (reason) { setTableNotice(String(reason)); }
  };
  const saveLight = async (sheet: Sheet, exportConfig: SheetExport) => {
    if (!sheetTemplate) return;
    try {
      setTables(await api.updateSheetExport(sheetTemplate, sheet.name, exportConfig));
      setTableNotice(`「${sheet.name}」已切换为${sheetLightState({ ...sheet, export: exportConfig }).label}，已写入数据库并立即刷新`);
    } catch (reason) { setTableNotice(String(reason)); }
  };
  /** 属性旁一键检定：按该属性目标值掷 1d100（普通难度），结果就地显示并落骰志。 */
  const rollAttribute = async (rowKey: string, attribute: string, raw: string) => {
    if (!chat) return;
    const target = Number(raw);
    if (!Number.isFinite(target) || target <= 0) { setTableNotice(`「${attribute}」没有数值，无法检定`); return; }
    setRollingKey(rowKey);
    try {
      const result = await api.diceCheck(chat.id, '1d100', Math.round(target), '普通');
      setRollResults((prev) => ({ ...prev, [rowKey]: result }));
      const tierLabel = result.tier ?? (result.success ? '成功' : '失败');
      onFillDraft?.(`检定｜${attribute} 1d100 = ${result.total}${result.target != null ? ` / ${result.target}` : ''} → ${tierLabel}`);
    } catch (reason) { setTableNotice(String(reason)); }
    finally { setRollingKey(''); }
  };
  const setCell = (table: string, index: number, column: string, value: string) => {
    setTableData((current) => ({ ...current, [table]: current[table].map((row, rowIndex) => rowIndex === index ? { ...row, [column]: value } : row) }));
  };
  const toggleWorldbookEntry = async (target: WorldBookPreviewEntry, nextEnabled: boolean) => {
    if (!chat) return;
    try {
      const latestCard = typeof api.readCard === 'function' ? await api.readCard(chat.cardId) : card;
      const book = latestCard?.book;
      if (!book) return;
      const entries = book.entries.map((entry, idx) => {
        const matches = idx === target.index || (target.uid != null && entry.id === target.uid);
        if (!matches) return entry.raw ?? { ...entry };
        const rawObj = entry.raw && typeof entry.raw === 'object' ? { ...(entry.raw as Record<string, unknown>) } : {
          uid: entry.id ?? idx,
          comment: entry.comment,
          key: entry.keys,
          keysecondary: entry.secondaryKeys,
          content: entry.content,
          constant: entry.constant,
          selective: entry.selective,
          order: entry.insertionOrder,
        };
        return { ...rawObj, enabled: nextEnabled, disable: !nextEnabled };
      });
      await api.updateCardBook(chat.cardId, entries, book.name, book.scanDepth, book.tokenBudget, book.recursive);
      const nextPreview = await api.previewPrompt(chat.id);
      setPreview(nextPreview);
      setPromptNotice(`已${nextEnabled ? '启用' : '停用'}世界书条目「${target.comment || `条目 ${target.index + 1}`}」`);
      await onCardUpdated?.();
    } catch (reason) {
      setPromptNotice(`世界书切换失败：${String(reason)}`);
    }
  };
  const fallbackUserChars = messages.filter((m) => m.role === 'user').reduce((sum, m) => sum + m.content.replace(/\s+/g, '').length, 0);
  const fallbackAssistantChars = messages.filter((m) => m.role !== 'user').reduce((sum, m) => sum + m.content.replace(/\s+/g, '').length, 0);
  const userChars = preview?.userChars ?? fallbackUserChars;
  const assistantChars = preview?.assistantChars ?? fallbackAssistantChars;
  const promptWorldbookEntries: WorldBookPreviewEntry[] = preview?.worldBookEntries ?? (card?.book?.entries.map((entry, index) => {
    const label = entry.comment.trim() || entry.content.slice(0, 24);
    const activeSet = new Set(preview?.activatedWorldBook ?? []);
    return {
      index,
      uid: entry.id ?? null,
      comment: label,
      keys: entry.keys,
      enabled: entry.enabled,
      constant: entry.constant,
      activated: Boolean(entry.enabled && (activeSet.has(label) || (entry.comment && activeSet.has(entry.comment)))),
    };
  }) ?? []);
  const wbNeedle = wbQuery.trim().toLowerCase();
  const visibleWorldbookEntries = promptWorldbookEntries.filter((entry) => {
    if (wbFilter === 'active' && !(entry.enabled && entry.activated)) return false;
    if (wbFilter === 'inactive' && !(entry.enabled && !entry.activated)) return false;
    if (wbFilter === 'disabled' && entry.enabled) return false;
    if (!wbNeedle) return true;
    return entry.comment.toLowerCase().includes(wbNeedle) || entry.keys.some((k) => k.toLowerCase().includes(wbNeedle));
  });
  const usageSummaryStats = usage ? summarizeUsage(usage) : null;
  const formattedUsageCost = usageSummaryStats ? formatCostUsd(usageSummaryStats.estimatedCostUsd) : '';

  const content = <>
    {tab === 'state' && <div className="inspector-content" {...uia(UIA_IDS.inspector.content, '检查器内容')}>
      <div className="metric-grid"><div><strong>{chat?.floors ?? 0}</strong><span>楼层</span></div><div><strong>{card?.book?.entries.length ?? 0}</strong><span>世界书</span></div></div>
      <div className="panel-heading"><span>当前楼变量快照</span><span>{last ? `#${last.seq}` : '—'}</span></div>
      <VariableEditor
        value={variables}
        baseline={last?.variables ?? '{}'}
        onChange={setVariables}
      />
      <button className="primary full" {...uia(UIA_IDS.inspector.saveVariables, '保存变量')} disabled={!last} onClick={() => void onSaveVariables(last!.id, variables).then(() => setNotice('已保存')).catch((error) => setNotice(String(error)))}><Save size={15} />保存变量</button>
      <button className="secondary full" {...uia(UIA_IDS.inspector.settleMvu, '按 MVU 规则二次结算')} disabled={!last || settling} onClick={() => void settle()}>{settling ? <RefreshCw size={14} className="spin" /> : <Activity size={14} />}按 MVU 规则二次结算</button>
      {notice && <p className="muted small">{notice}</p>}
      <div className="info-note">变量与当前正文版本关联，切换版本时将恢复对应快照；无内联补丁时可手动二次结算。</div>
    </div>}
    {tab === 'table' && <div className="inspector-content">
      <div className="panel-heading"><span>当前对话记录表</span><span>{tables.length} 表</span></div>
      {tables.length > 0 && <div className="sheet-toolbar">
        <div className="sheet-search"><Search size={12} /><input value={sheetQuery} onChange={(event) => setSheetQuery(event.target.value)} placeholder="搜索本表全部字段" /></div>
        <button type="button" className={`sheet-sort${sheetDesc ? ' on' : ''}`} onClick={() => setSheetDesc((value) => !value)} title={sheetDesc ? '当前倒序，点击恢复正序' : '当前正序，点击切换倒序'}>{sheetDesc ? '倒序' : '正序'}</button>
      </div>}
      {tables.length > 1 && (
        <div style={{ marginBottom: 8 }}>
          <Chips
            value={activeTable}
            onChange={setActiveTable}
            ariaLabel="切换记录表"
            options={[
              { value: '__all__', label: '全部' },
              ...tables.map((s) => {
                const count = (tableData[s.schema?.table ?? s.name] ?? []).length;
                return { value: s.schema?.table ?? s.name, label: count ? `${s.name} ${count}` : s.name };
              }),
            ]}
          />
        </div>
      )}
      {tables.length === 0 && <div className="empty-panel"><Database size={20} /><p>请先在设置中心 → 表格导入模板。</p></div>}
      {tables.filter((s) => activeTable === '__all__' || (s.schema?.table ?? s.name) === activeTable).map((sheet) => {
        const key = sheet.schema?.table ?? sheet.name;
        const rows = tableData[key] ?? [];
        const light = sheetLightState(sheet, rows);
        const enabled = light.light !== 'off';
        const needle = sheetQuery.trim().toLowerCase();
        const matched = rows
          .map((row, index) => ({ row, index }))
          .filter(({ row }) => !needle || Object.values(row).some((value) => String(value ?? '').toLowerCase().includes(needle)));
        const ordered = sheetDesc ? [...matched].reverse() : matched;
        const editing = editingTable === key;
        return <div className={`inspector-table-block${editing ? ' is-editing' : ''}`} key={key}><div className="panel-heading"><span>{sheet.name}</span><span className="panel-heading-actions">{!editing && <button className="text-button" onClick={() => startTableEdit(key)}><Pencil size={12} />编辑</button>}<button className="text-button" onClick={() => setRefillSheet(sheet)}><RefreshCw size={12} />重填</button><span>{rows.length} 行</span></span></div>
          <div className="sheet-light-head">
            <StatusLight light={light.light} label={shortLightLabel(light.light)}
              onClick={enabled ? () => void saveLight(sheet, toggleSheetLight(sheet)) : undefined}
              title={enabled ? `点击切换为${light.light === 'blue' ? '关键词触发' : '常驻'}` : '该表按 Kotlin 规则不进入世界书'} />
            {(sheet.frequency && sheet.frequency > 1)
              ? <span className="muted small">每 {sheet.frequency} 层随填表更新</span>
              : sheet.periodic ? <span className="muted small">定期随填表更新</span> : null}
          </div>
          <div className="sheet-card-list">
            {ordered.length === 0 ? (
              <div className="sheet-empty-card">{rows.length === 0 ? '空表 · 等待模型填表或展开下方 SQL 手动写入' : `没有匹配「${sheetQuery}」的行`}</div>
            ) : ordered.map(({ row, index }) => {
              const cols = sheet.schema?.columns ?? [];
              const titleCol = cols.find((c) => c.name !== 'row_id') ?? cols[0];
              const cardTitle = (titleCol ? row[titleCol.name] : '') || `记录 #${row.row_id ?? index + 1}`;
              const rowState = enabled ? rowLight(sheet, row) : 'off';
              const next = toggleRowLight(sheet, rows, index);
              return (
                <article key={index} className={`sheet-row-card${editing ? ' is-editing' : ''}`}
                  onClick={editing ? undefined : (event) => {
                    const hit = (event.target as HTMLElement | null)?.closest?.('button, input, textarea, a');
                    if (hit) return;
                    startTableEdit(key);
                  }}
                  title={editing ? undefined : '点击进入编辑'}>
                  <header className="sheet-row-head">
                    <strong className="sheet-row-title">{cardTitle}</strong>
                    <span className="sheet-row-meta">
                      <span className="sheet-row-id">#{row.row_id ?? index + 1}</span>
                      <StatusLight
                        compact
                        light={rowState}
                        onClick={next ? () => void saveLight(sheet, next) : undefined}
                        title={next ? `点击把第 ${index + 1} 行切换为${rowState === 'blue' ? '关键词触发' : '常驻'}` : '该表不进入世界书'}
                      />
                    </span>
                  </header>
                  <div className="sheet-row-fields">
                    {cols.filter((c) => c.name !== 'row_id').map((column) => {
                      const cellValue = row[column.name] ?? '';
                      const isBaseAttrs = column.name === 'base_attributes' || column.label === '基础属性';
                      const isSpecialAttrs = column.name === 'special_attributes' || column.label === '特有属性';
                      if (isBaseAttrs || isSpecialAttrs) {
                        const numeric = isBaseAttrs;
                        const pairs = numeric ? parseBaseAttributes(cellValue) : parseAttrPairs(cellValue);
                        if (pairs.length > 0) {
                          return (
                            <div key={column.name} className="sheet-field-item sheet-field-full">
                              <span className="sheet-field-label">{column.label}{numeric ? '（5–95）' : ''}</span>
                              <div className="sheet-stat-grid">
                                {pairs.map((pair, pairIdx) => {
                                  const tier = attrTierLabel(pair.value);
                                  const rollKey = `${key}:${index}:${column.name}:${pair.key}`;
                                  const rolled = rollResults[rollKey];
                                  return (
                                    <label key={pair.key} className="sheet-stat-cell">
                                      <span className="sheet-stat-head">
                                        <span>{pair.key}</span>
                                        <span className="sheet-stat-head-right">
                                          {tier && <em className={`sheet-stat-tier${tier === '破格' || tier === '极限' ? ' is-high' : ''}`}>{tier}</em>}
                                          <button
                                            type="button"
                                            className="sheet-stat-dice"
                                            disabled={rollingKey === rollKey || !Number(pair.value)}
                                            title={`按「${pair.key}」${pair.value || 0} 掷 1d100`}
                                            onClick={(event) => { event.preventDefault(); event.stopPropagation(); void rollAttribute(rollKey, pair.key, pair.value); }}
                                          ><Dices size={11} /></button>
                                        </span>
                                      </span>
                                      {editing ? (
                                        <input
                                          type={numeric ? 'number' : 'text'}
                                          min={numeric ? 5 : undefined}
                                          max={numeric ? 95 : undefined}
                                          value={pair.value}
                                          placeholder={numeric ? '50' : '—'}
                                          onChange={(event) => {
                                            const nextPairs = pairs.map((p, i) => (i === pairIdx ? { ...p, value: event.target.value } : p));
                                            setCell(key, index, column.name, formatAttrPairs(nextPairs));
                                          }}
                                        />
                                      ) : (
                                        <span className="sheet-stat-value">{pair.value || '—'}</span>
                                      )}
                                      {rolled && <span className={`sheet-stat-roll${rolled.success ? '' : ' is-fail'}`}>{rolled.total} / {rolled.target ?? ''} · {rolled.tier ?? (rolled.success ? '成功' : '失败')}</span>}
                                    </label>
                                  );
                                })}
                              </div>
                            </div>
                          );
                        }
                      }
                      const shortEnoughForPairs = cellValue.length > 0 && cellValue.length <= 80 && !cellValue.includes('\n');
                      const pairField = shortEnoughForPairs ? parsePairField(cellValue) : null;
                      const isLong = cellValue.length > 40 || cellValue.includes('\n')
                        || /外貌|描述|经历|纪要|详情|事件|背景|性格|备注|摘要|关系|外观|特有属性|special_attributes|summary|desc|note|detail/i.test(column.label + column.name);
                      if (pairField) {
                        return (
                          <div key={column.name} className="sheet-field-item sheet-field-full">
                            <span className="sheet-field-label">{column.label}</span>
                            <div className="sheet-stat-grid">
                              {pairField.map((pair, pairIdx) => {
                                const tier = attrTierLabel(pair.value);
                                const rollKey = `${key}:${index}:${column.name}:${pair.key}`;
                                const rolled = rollResults[rollKey];
                                return (
                                  <label key={pair.key} className="sheet-stat-cell">
                                    <span className="sheet-stat-head">
                                      <span>{pair.key}</span>
                                      <span className="sheet-stat-head-right">
                                        {tier && <em className={`sheet-stat-tier${tier === '破格' || tier === '极限' ? ' is-high' : ''}`}>{tier}</em>}
                                        {Number(pair.value) > 0 && (
                                          <button
                                            type="button"
                                            className="sheet-stat-dice"
                                            disabled={rollingKey === rollKey}
                                            title={`按「${pair.key}」${pair.value} 掷 1d100`}
                                            onClick={(event) => { event.preventDefault(); event.stopPropagation(); void rollAttribute(rollKey, pair.key, pair.value); }}
                                          ><Dices size={11} /></button>
                                        )}
                                      </span>
                                    </span>
                                    {editing ? (
                                      <input
                                        value={pair.value}
                                        placeholder="—"
                                        onChange={(event) => {
                                          const nextPairs = pairField.map((p, i) => (i === pairIdx ? { ...p, value: event.target.value } : p));
                                          setCell(key, index, column.name, formatAttrPairs(nextPairs));
                                        }}
                                      />
                                    ) : (
                                      <span className="sheet-stat-value">{pair.value || '—'}</span>
                                    )}
                                    {rolled && <span className={`sheet-stat-roll${rolled.success ? '' : ' is-fail'}`}>{rolled.total} / {rolled.target ?? ''} · {rolled.tier ?? (rolled.success ? '成功' : '失败')}</span>}
                                  </label>
                                );
                              })}
                            </div>
                          </div>
                        );
                      }
                      return (
                        <label key={column.name} className={`sheet-field-item${isLong ? ' sheet-field-full' : ''}`}>
                          <span className="sheet-field-label">{column.label}</span>
                          {editing ? (isLong ? (
                            <textarea
                              rows={Math.min(5, Math.max(2, Math.ceil(Math.max(cellValue.length, 28) / 28)))}
                              value={cellValue}
                              placeholder="—"
                              onChange={(event) => setCell(key, index, column.name, event.target.value)}
                            />
                          ) : (
                            <input
                              value={cellValue}
                              placeholder="—"
                              onChange={(event) => setCell(key, index, column.name, event.target.value)}
                            />
                          )) : (
                            <span className={`sheet-field-value${isLong ? ' is-long' : ''}`}>{cellValue || '—'}</span>
                          )}
                        </label>
                      );
                    })}
                  </div>
                </article>
              );
            })}
          </div>
          {editing && <div className="sheet-edit-bar">
            <button className="primary" onClick={() => void commitTableEdit(sheet.name)}><Save size={13} />保存修改</button>
            <button className="secondary" onClick={cancelTableEdit}>取消</button>
          </div>}
        </div>;
      })}
      {tables.length > 0 && <details className="sql-details">
          <summary>高级：手动执行 SQL</summary>
          <div className="sql-box"><label>执行 SQL（INSERT / UPDATE / DELETE）<textarea rows={3} value={sql} onChange={(event) => setSql(event.target.value)} placeholder="UPDATE actors SET 姓名 = '艾拉' WHERE row_id = 1;" spellCheck={false} /></label><button className="secondary" onClick={() => void runSql()}><Search size={14} />执行</button></div>
        </details>}
      {tableNotice && <p className="muted small pre">{tableNotice}</p>}
    </div>}
    {tab === 'prompt' && <div className="inspector-content">
      <div className="panel-heading"><span>最终提示词</span><span>{preview?.tokens ?? 0} tokens</span></div>
      {!preview && <div className="empty-panel"><FileText size={20} /><p>选择对话后可预览最终发送内容。</p></div>}
      {preview && <>
        <div className="prompt-meta">
          <span>消息 {preview.messages.length}</span>
          <span>玩家 {userChars} 字 · 助手 {assistantChars} 字</span>
          <button onClick={() => void api.previewPrompt(chat!.id).then(setPreview)}><RefreshCw size={12} />刷新</button>
        </div>
        {preview.activatedWorldBook.length > 0 && <p className="world-hits">命中世界书：{preview.activatedWorldBook.join('、')}</p>}
        {promptWorldbookEntries.length > 0 && <div className="prompt-worldbook-inspector">
          <div className="wb-filter-row" role="group" aria-label="世界书筛选">
            {([
              ['all', `全部 ${promptWorldbookEntries.length}`],
              ['active', `已激活 ${promptWorldbookEntries.filter((e) => e.enabled && e.activated).length}`],
              ['inactive', `未激活 ${promptWorldbookEntries.filter((e) => e.enabled && !e.activated).length}`],
              ['disabled', `未启用 ${promptWorldbookEntries.filter((e) => !e.enabled).length}`],
            ] as const).map(([key, label]) => (
              <button key={key} type="button" className={wbFilter === key ? 'active' : ''} onClick={() => setWbFilter(key)}>{label}</button>
            ))}
          </div>
          <input className="wb-search-input" value={wbQuery} onChange={(event) => setWbQuery(event.target.value)} placeholder="搜索世界书注释或关键词…" />
          <div className="wb-entry-list">
            {visibleWorldbookEntries.map((entry) => (
              <div key={`${entry.index}-${entry.uid ?? 'x'}`} className={`wb-entry-row ${entry.enabled ? (entry.activated ? 'activated' : 'inactive') : 'disabled'}`}>
                <div className="wb-entry-copy">
                  <strong>{entry.comment || `条目 ${entry.index + 1}`}</strong>
                  <small>{entry.constant ? '常驻' : entry.keys.join(', ') || '无关键词'} · {entry.enabled ? (entry.activated ? '已激活' : '未激活') : '未启用'}</small>
                </div>
                <Switch label={`切换 ${entry.comment || `条目 ${entry.index + 1}`}`} checked={entry.enabled} onChange={(next) => void toggleWorldbookEntry(entry, next)} />
              </div>
            ))}
          </div>
        </div>}
        <div className="prompt-messages">{preview.messages.map((message, index) => <details key={index} open={index === 0}><summary><span>{message.role}</span><small>{message.content.length} 字符</small></summary><pre>{message.content}</pre></details>)}</div>
      </>}
      {promptNotice && <p className="muted small">{promptNotice}</p>}
    </div>}
    {tab === 'card' && <div className="inspector-content prose-panel">
      <h3>{card?.name ?? '未选择角色'}</h3><p>{card?.description || '未选择角色卡'}</p>
      <div className="form-grid two"><button className="secondary" disabled={!card} onClick={onOpenCardStudio}><BookOpen size={14} />打开角色卡工坊</button><button className="secondary" onClick={onOpenWorldbooks}><BookOpen size={14} />打开世界书库</button></div>
      {card?.personality && <><h4>性格</h4><p>{card.personality}</p></>}
      {card?.book && <><h4>世界书 · {card.book.entries.length}</h4><div className="entry-list">{card.book.entries.slice(0, 20).map((entry, index) => <div key={entry.id ?? index}><strong>{entry.comment || `条目 ${index + 1}`}</strong><span>{entry.constant ? '常驻' : entry.keys.join(', ') || '无关键词'} · {entry.enabled ? '启用' : '关闭'}</span></div>)}</div></>}
    </div>}
    {tab === 'run' && <div className="inspector-content">
      <div className={`run-state ${generation?.phase ?? 'idle'}`}><span className="status-dot" /><div><strong>{generation?.phase === 'running' ? '正在生成' : generation?.phase === 'error' ? '生成失败' : generation?.phase === 'cancelled' ? '已停止' : '等待指令'}</strong><span>{generation?.generationId.slice(0, 8) ?? '无活动任务'}</span></div></div>
      <dl className="run-details"><div><dt>正文字符</dt><dd>{generation?.text.length ?? 0}</dd></div><div><dt>协议</dt><dd>SSE 流式</dd></div><div><dt>提示词历史</dt><dd>完整历史（不随分页裁剪）</dd></div><div><dt>状态处理</dt><dd>MVU + 记录表</dd></div></dl>
      <div className="panel-heading"><span>本轮用量</span><button onClick={() => { if (chat) void api.usageStats(chat.id).then(setUsage).catch(() => setUsage(null)); }}><RefreshCw size={12} />刷新</button></div>
      {!usage || usage.rounds.length === 0 || !usageSummaryStats ? <p className="muted small">暂无用量记录</p> : <>
        <dl className="run-details">
          <div><dt>调用次数</dt><dd>{usage.totals.calls}</dd></div>
          <div><dt>输入 tokens</dt><dd>{usage.totals.inputTokens}</dd></div>
          <div><dt>缓存 tokens</dt><dd>{usage.totals.cachedTokens}（命中 {usageSummaryStats.cacheHitPct}%）</dd></div>
          <div><dt>输出 tokens</dt><dd>{usage.totals.outputTokens}</dd></div>
          <div><dt>工具调用</dt><dd>{usage.totals.toolCalls}</dd></div>
          <div><dt>平均首字</dt><dd>{usageSummaryStats.firstTokenMillis}ms</dd></div>
          <div><dt>总耗时</dt><dd>{(usage.totals.millis / 1000).toFixed(1)}s</dd></div>
          <div><dt>估算费用</dt><dd>{formattedUsageCost || '—'}</dd></div>
        </dl>
        {usageSummaryStats.stages.length > 0 && (
          <div className="usage-stages-panel">
            <div className="usage-stage-bar" role="img" aria-label="阶段耗时占比条">
              {usageSummaryStats.stages.map((st) => (
                <span
                  key={st.stage}
                  style={{ width: `${Math.max(4, st.sharePct)}%`, background: stageColor(st.stage) }}
                  title={`${stageLabel(st.stage)} · ${(st.millis / 1000).toFixed(1)}s (${st.sharePct}%)`}
                />
              ))}
            </div>
            <div className="usage-stage-legend">
              {usageSummaryStats.stages.map((st) => (
                <span key={st.stage} className="usage-stage-pill">
                  <i style={{ background: stageColor(st.stage) }} />
                  {stageLabel(st.stage)} {st.sharePct}% · {(st.millis / 1000).toFixed(1)}s
                </span>
              ))}
            </div>
          </div>
        )}
        <div className="usage-rounds">
          {usage.rounds.slice(-8).reverse().map((record, index) => (
            <div className="usage-row" key={`${record.at}-${index}`}>
              <span className="usage-stage">{stageLabel(record.stage)}</span>
              <span className="usage-model">{record.model || '—'}</span>
              <span className="usage-tokens">
                {record.inputTokens} → {record.outputTokens} · {record.millis}ms
                {record.firstTokenMillis > 0 ? ` · 首字 ${record.firstTokenMillis}ms` : ''}
                {record.costUsd ? ` · ${formatCostUsd(record.costUsd)}` : ''}
              </span>
            </div>
          ))}
        </div>
      </>}
      {generation?.error && <p className="error-banner">{generation.error}</p>}
    </div>}
    {refillSheet && chat && <SheetRefillDialog chatId={chat.id} sheet={refillSheet}
      rows={tableData[refillSheet.schema?.table ?? refillSheet.name] ?? []}
      onClose={() => setRefillSheet(null)}
      onSaved={(data) => { setTableData(data); setTableNotice(`已重填「${refillSheet.name}」；其他表未改动`); }} />}
  </>;

  if (dialogView) {
    return <div className="panel-dialog-backdrop" role="presentation" onClick={onCloseDialog}>
      <section className={`panel-dialog${dialogView === 'prompt' ? ' is-wide' : ''}`} role="dialog" aria-label={DIALOG_TITLES[dialogView]} onClick={(event) => event.stopPropagation()}>
        <header className="panel-dialog-head">
          <strong>{DIALOG_TITLES[dialogView]}</strong>
          <button type="button" className="icon-button" aria-label="关闭" onClick={onCloseDialog}><X size={16} /></button>
        </header>
        <div className="panel-dialog-body">{content}</div>
      </section>
    </div>;
  }

  return <aside className="inspector" {...uia(UIA_IDS.inspector.root, '检查器')}>
    <div className="inspector-tabs" role="tablist" {...uia(UIA_IDS.inspector.tabs, '检查器标签')}>
      <button role="tab" aria-selected={tab === 'state'} {...uia(`${UIA_IDS.inspector.tabPrefix}state`, '状态')} className={tab === 'state' ? 'active' : ''} onClick={() => setTab('state')}><Braces size={14} />状态</button>
      <button role="tab" aria-selected={tab === 'table'} {...uia(`${UIA_IDS.inspector.tabPrefix}table`, '表格')} className={tab === 'table' ? 'active' : ''} onClick={() => setTab('table')}><Database size={14} />表格</button>
    </div>
    {content}
  </aside>;
}
