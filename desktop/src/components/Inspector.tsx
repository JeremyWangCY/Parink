import { useEffect, useState } from 'react';
import {
  Activity, BookOpen, Braces, Database, FileText, Layers, RefreshCw, Save, Search,
} from './icons';
import { api } from '../lib/api';
import type {
  CharacterCard, ChatMemory, ChatSummary, GenerationEvent, Message, PromptPreview, Sheet, SheetExport, TableData, UsageSummary,
} from '../types';
import { rowLight, sheetLightState, toggleRowLight, toggleSheetLight } from '../lib/sheetLights';
import { StatusLight } from './StatusLight';
import { SheetRefillDialog } from './SheetRefillDialog';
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
}

type Tab = 'state' | 'table' | 'memory' | 'prompt' | 'card' | 'run';

export function Inspector({ chat, card, messages, generation, profileId, onSaveVariables, onOpenCardStudio, onOpenWorldbooks }: Props) {
  const [tab, setTab] = useState<Tab>('state');
  const last = messages.at(-1);
  const [variables, setVariables] = useState('');
  const [notice, setNotice] = useState('');
  const [settling, setSettling] = useState(false);
  const [tables, setTables] = useState<Sheet[]>([]);
  const [sheetTemplate, setSheetTemplate] = useState('');
  const [tableData, setTableData] = useState<TableData>({});
  const [refillSheet, setRefillSheet] = useState<Sheet | null>(null);
  const [sql, setSql] = useState('');
  const [tableNotice, setTableNotice] = useState('');
  const [memory, setMemory] = useState<ChatMemory | null>(null);
  const [summaryFrom, setSummaryFrom] = useState(1);
  const [summaryTo, setSummaryTo] = useState(4);
  const [summaryText, setSummaryText] = useState('');
  const [memoryNotice, setMemoryNotice] = useState('');
  const [preview, setPreview] = useState<PromptPreview | null>(null);
  const [promptNotice, setPromptNotice] = useState('');
  const [usage, setUsage] = useState<UsageSummary | null>(null);

  useEffect(() => { setVariables(last?.variables ?? '{\n  \n}'); setNotice(''); }, [last?.id, last?.variables]);
  useEffect(() => { setRefillSheet(null); }, [chat?.id]);
  useEffect(() => {
    if (!chat) { setTables([]); setSheetTemplate(''); setTableData({}); setMemory(null); setPreview(null); return; }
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
  }, [tab, chat?.id, messages.length]);
  useEffect(() => {
    if (!chat || tab !== 'memory') return;
    let alive = true;
    const lastSeq = messages.at(-1)?.seq ?? 1;
    setSummaryTo(lastSeq);
    void api.getMemory(chat.id).then((loaded) => {
      if (!alive) return;
      setMemory(loaded);
      setSummaryFrom(Math.max(1, (loaded.summaries.at(-1)?.to ?? 0) + 1));
    }).catch((reason) => { if (alive) setMemoryNotice(String(reason)); });
    return () => { alive = false; };
  }, [tab, chat?.id, messages.length]);
  useEffect(() => {
    if (!chat || tab !== 'prompt') return;
    void api.previewPrompt(chat.id).then(setPreview).catch((reason) => setPromptNotice(String(reason)));
  }, [tab, chat?.id, messages.length]);
  useEffect(() => {
    if (!chat || tab !== 'run') return;
    void api.usageStats(chat.id).then(setUsage).catch(() => setUsage(null));
  }, [tab, chat?.id, messages.length]);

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
  const saveTables = async () => {
    if (!chat) return;
    try { setMemory(await api.saveTableData(chat.id, tableData)); setTableNotice('已保存当前对话表数据'); }
    catch (reason) { setTableNotice(String(reason)); }
  };
  const runSql = async () => {
    if (!chat || !sql.trim()) return;
    try {
      const result = await api.runTableSql(chat.id, sql);
      setTableData(result.data); setSql('');
      setTableNotice(result.failures.length ? result.failures.join('\n') : `已执行 ${result.changed} 条 SQL`);
    } catch (reason) { setTableNotice(String(reason)); }
  };
  const saveSummary = async () => {
    if (!chat) return;
    try {
      setMemory(await api.saveMemorySummary(chat.id, summaryFrom, summaryTo, summaryText));
      setSummaryText(''); setMemoryNotice('纪要已保存');
    } catch (reason) { setMemoryNotice(String(reason)); }
  };
  const deleteSummary = async (from: number) => {
    if (!chat) return;
    setMemory(await api.deleteMemorySummary(chat.id, from));
  };
  const saveLight = async (sheet: Sheet, exportConfig: SheetExport) => {
    if (!sheetTemplate) return;
    try {
      setTables(await api.updateSheetExport(sheetTemplate, sheet.name, exportConfig));
      setTableNotice(`「${sheet.name}」已切换为${sheetLightState({ ...sheet, export: exportConfig }).label}，已写入数据库并立即刷新`);
    } catch (reason) { setTableNotice(String(reason)); }
  };
  const setCell = (table: string, index: number, column: string, value: string) => {
    setTableData((current) => ({ ...current, [table]: current[table].map((row, rowIndex) => rowIndex === index ? { ...row, [column]: value } : row) }));
  };

  return <aside className="inspector" {...uia(UIA_IDS.inspector.root, '检查器')}>
    <div className="inspector-tabs" role="tablist" {...uia(UIA_IDS.inspector.tabs, '检查器标签')}>
      <button role="tab" aria-selected={tab === 'state'} {...uia(`${UIA_IDS.inspector.tabPrefix}state`, '状态')} className={tab === 'state' ? 'active' : ''} onClick={() => setTab('state')}><Braces size={14} />状态</button>
      <button role="tab" aria-selected={tab === 'table'} {...uia(`${UIA_IDS.inspector.tabPrefix}table`, '表格')} className={tab === 'table' ? 'active' : ''} onClick={() => setTab('table')}><Database size={14} />表格</button>
      <button role="tab" aria-selected={tab === 'memory'} {...uia(`${UIA_IDS.inspector.tabPrefix}memory`, '记忆')} className={tab === 'memory' ? 'active' : ''} onClick={() => setTab('memory')}><Layers size={14} />记忆</button>
      <button role="tab" aria-selected={tab === 'prompt'} {...uia(`${UIA_IDS.inspector.tabPrefix}prompt`, '提示')} className={tab === 'prompt' ? 'active' : ''} onClick={() => setTab('prompt')}><FileText size={14} />提示</button>
      <button role="tab" aria-selected={tab === 'card'} {...uia(`${UIA_IDS.inspector.tabPrefix}card`, '卡片')} className={tab === 'card' ? 'active' : ''} onClick={() => setTab('card')}><BookOpen size={14} />卡片</button>
      <button role="tab" aria-selected={tab === 'run'} {...uia(`${UIA_IDS.inspector.tabPrefix}run`, '运行')} className={tab === 'run' ? 'active' : ''} onClick={() => setTab('run')}><Activity size={14} />运行</button>
    </div>
    {tab === 'state' && <div className="inspector-content" {...uia(UIA_IDS.inspector.content, '检查器内容')}>
      <div className="metric-grid"><div><strong>{chat?.floors ?? 0}</strong><span>楼层</span></div><div><strong>{card?.book?.entries.length ?? 0}</strong><span>世界书</span></div></div>
      <div className="panel-heading"><span>当前楼变量快照</span><span>{last ? `#${last.seq}` : '—'}</span></div>
      <textarea className="code-editor" {...uia(UIA_IDS.inspector.variables, '变量快照编辑器')} value={variables} onChange={(event) => setVariables(event.target.value)} spellCheck={false} />
      <button className="secondary full" {...uia(UIA_IDS.inspector.saveVariables, '保存变量')} disabled={!last} onClick={() => void onSaveVariables(last!.id, variables).then(() => setNotice('已保存')).catch((error) => setNotice(String(error)))}><Save size={15} />保存变量</button>
      <button className="secondary full" {...uia(UIA_IDS.inspector.settleMvu, '按 MVU 规则二次结算')} disabled={!last || settling} onClick={() => void settle()}>{settling ? <RefreshCw size={14} className="spin" /> : <Activity size={14} />}按 MVU 规则二次结算</button>
      {notice && <p className="muted small">{notice}</p>}
      <div className="info-note">变量与当前正文版本关联，切换版本时将恢复对应快照；无内联补丁时可手动二次结算。</div>
    </div>}
    {tab === 'table' && <div className="inspector-content">
      <div className="panel-heading"><span>当前对话记录表</span><span>{tables.length} 表</span></div>
      {tables.length === 0 && <div className="empty-panel"><Database size={20} /><p>请先在设置中心 → 表格导入模板。</p></div>}
      {tables.map((sheet) => {
        const key = sheet.schema?.table ?? sheet.name;
        const rows = tableData[key] ?? [];
        const light = sheetLightState(sheet, rows);
        const enabled = light.light !== 'off';
        return <div className="inspector-table-block" key={key}><div className="panel-heading"><span>{sheet.name}</span><span className="panel-heading-actions"><button className="text-button" onClick={() => setRefillSheet(sheet)}><RefreshCw size={12} />重填</button><span>{rows.length} 行</span></span></div>
          <div className="sheet-light-head">
            <StatusLight light={light.light} label={light.label} detail={light.detail}
              onClick={enabled ? () => void saveLight(sheet, toggleSheetLight(sheet)) : undefined}
              title={enabled ? `点击切换为${light.light === 'blue' ? '绿灯·触发' : '蓝灯·常驻'}` : '该表按 Kotlin 规则不进入世界书'} />
            {(sheet.frequency && sheet.frequency > 1)
              ? <span className="muted small">每 {sheet.frequency} 层随填表更新</span>
              : sheet.periodic ? <span className="muted small">定期随填表更新</span> : null}
          </div>
          <div className="mini-table-wrap"><table className="mini-table"><thead><tr><th className="table-light-cell">状态灯</th>{sheet.schema?.columns.map((column) => <th key={column.name}>{column.label}</th>)}</tr></thead><tbody>
            {rows.length === 0 ? <tr><td colSpan={(sheet.schema?.columns.length ?? 0) + 1} className="empty-row">空表 · 可用 SQL 或等待模型填表</td></tr> : rows.map((row, index) => {
              const rowState = enabled ? rowLight(sheet, row) : 'off';
              const next = toggleRowLight(sheet, rows, index);
              return <tr key={index}><td className="table-light-cell"><StatusLight compact light={rowState}
                onClick={next ? () => void saveLight(sheet, next) : undefined}
                title={next ? `点击把第 ${index + 1} 行切换为${rowState === 'blue' ? '绿灯·触发' : '蓝灯·常驻'}` : '该表不进入世界书'} /></td>{sheet.schema?.columns.map((column) => <td key={column.name}><input value={row[column.name] ?? ''} onChange={(event) => setCell(key, index, column.name, event.target.value)} /></td>)}</tr>;
            })}
          </tbody></table></div>
        </div>;
      })}
      {tables.length > 0 && <><button className="secondary full" onClick={() => void saveTables()}><Save size={14} />保存表数据</button>
        <div className="sql-box"><label>执行 SQL（INSERT / UPDATE / DELETE）<textarea rows={4} value={sql} onChange={(event) => setSql(event.target.value)} placeholder="UPDATE actors SET 姓名 = '艾拉' WHERE row_id = 1;" spellCheck={false} /></label><button onClick={() => void runSql()}><Search size={14} />执行</button></div></>}
      {tableNotice && <p className="muted small pre">{tableNotice}</p>}
    </div>}
    {tab === 'memory' && <div className="inspector-content">
      <div className="panel-heading"><span>长期记忆纪要</span><span>{memory?.summaries.length ?? 0} 条</span></div>
      {!memory?.summaries.length && <div className="empty-panel"><Layers size={20} /><p>暂无纪要，可手动添加。</p></div>}
      {memory?.summaries.map((summary) => <article className="memory-item" key={summary.from}><header><strong>第 {summary.from}–{summary.to} 楼</strong><span><button type="button" style={{ color: 'var(--muted)', marginRight: 8 }} onClick={() => { setSummaryFrom(summary.from); setSummaryTo(summary.to); setSummaryText(summary.text); }}>编辑</button><button type="button" onClick={() => void deleteSummary(summary.from)}>删除</button></span></header><p>{summary.text}</p></article>)}
      <div className="memory-form"><div className="form-grid two"><label>起始楼<input type="number" min="1" value={summaryFrom} onChange={(event) => setSummaryFrom(Number(event.target.value))} /></label><label>结束楼<input type="number" min="1" value={summaryTo} onChange={(event) => setSummaryTo(Number(event.target.value))} /></label></div><label>纪要<textarea rows={5} value={summaryText} onChange={(event) => setSummaryText(event.target.value)} placeholder="概括这段楼层里的人物、地点、目标、关系变化与未解决冲突。" /></label><button className="secondary full" disabled={!summaryText.trim()} onClick={() => void saveSummary()}><Save size={14} />保存纪要</button></div>
      {memoryNotice && <p className="muted small">{memoryNotice}</p>}
      <div className="info-note">后续生成将把纪要注入 system 上下文；对应楼层被删除后纪要自动失效。</div>
    </div>}
    {tab === 'prompt' && <div className="inspector-content">
      <div className="panel-heading"><span>最终提示词</span><span>{preview?.tokens ?? 0} tokens</span></div>
      {!preview && <div className="empty-panel"><FileText size={20} /><p>选择对话后可预览最终发送内容。</p></div>}
      {preview && <>
        <div className="prompt-meta"><span>消息 {preview.messages.length}</span><span>世界书 {preview.activatedWorldBook.length}</span><button onClick={() => void api.previewPrompt(chat!.id).then(setPreview)}><RefreshCw size={12} />刷新</button></div>
        {preview.activatedWorldBook.length > 0 && <p className="world-hits">命中世界书：{preview.activatedWorldBook.join('、')}</p>}
        <div className="prompt-messages">{preview.messages.map((message, index) => <details key={index} open={index === 0}><summary><span>{message.role}</span><small>{message.content.length} 字符</small></summary><pre>{message.content}</pre></details>)}</div>
      </>}
      {promptNotice && <p className="error-banner">{promptNotice}</p>}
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
      {!usage || usage.rounds.length === 0 ? <p className="muted small">暂无用量记录</p> : <>
        <dl className="run-details">
          <div><dt>调用次数</dt><dd>{usage.totals.calls}</dd></div>
          <div><dt>输入 tokens</dt><dd>{usage.totals.inputTokens}</dd></div>
          <div><dt>缓存 tokens</dt><dd>{usage.totals.cachedTokens}</dd></div>
          <div><dt>输出 tokens</dt><dd>{usage.totals.outputTokens}</dd></div>
          <div><dt>工具调用</dt><dd>{usage.totals.toolCalls}</dd></div>
          <div><dt>总耗时</dt><dd>{(usage.totals.millis / 1000).toFixed(1)}s</dd></div>
        </dl>
        <div className="usage-rounds">
          {usage.rounds.slice(-8).reverse().map((record, index) => (
            <div className="usage-row" key={`${record.at}-${index}`}>
              <span className="usage-stage">{record.stage}</span>
              <span className="usage-model">{record.model || '—'}</span>
              <span className="usage-tokens">{record.inputTokens} → {record.outputTokens} · {record.millis}ms</span>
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
  </aside>;
}
