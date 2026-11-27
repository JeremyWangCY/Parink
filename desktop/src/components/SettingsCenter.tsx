import { useCallback, useEffect, useRef, useState } from 'react';
import { getVersion } from '@tauri-apps/api/app';
import { open as pickFile, save as saveDialog } from '@tauri-apps/plugin-dialog';
import {
  ChevronDown, ChevronLeft, ChevronRight, Database, Download, GalleryVerticalEnd, Import, Info, KeyRound, Palette, Plug, Plus, RefreshCw, Save, Activity,
  ScrollText, Settings2, Sparkles, Terminal, UserRound, Wand2, X, ArrowDown, ArrowUp, Trash2,
} from './icons';
import { useMobile } from '../lib/useMobile';
import { useBackHandler } from '../lib/backStack';
import { api } from '../lib/api';
import { formatCostUsd, stageColor, stageLabel as usageStageLabel, summarizeUsage } from '../lib/usage';
import { APP_VERSION, checkGithubUpdate, RELEASES_PAGE_URL, type UpdateCheckResult } from '../lib/version';
import { watchTheme } from '../lib/theme';
import type {
  DocumentSummary, GalleryGroup, Illustration, ImageFamily, ImagePreset, ModelProfile, PluginSourcePreview, Preset, PresetListEntry, RollbackSnapshotSummary, Sheet,
  SheetExport, SheetListEntry, Sampling, TableData, UsageSummary, WritingSkill,
} from '../types';
import { describeColumn, summarizeEntry } from '../lib/sheets';
import { rowLight, sheetLightState, shortLightLabel, toggleRowLight, toggleSheetLight } from '../lib/sheetLights';
import { StatusLight } from './StatusLight';
import {
  familyFromString, filterImagePresets, joinPositive, paramSetForFamily, splitPositive,
} from '../lib/imageFamily';
import {
  familyOfApi, IMAGE_APIS, imageApiFromString, imageApiOf, migrateBackendSettingsFromServices,
  paramSetForApi, parseBackendSettingsMap, upsertBackendService,
  type BackendSettings, type ImageApi,
} from '../lib/imageBackend';
import { WEB_SEARCH_PLUGIN_ID } from '../lib/webSearch';
import { isBuiltinPluginId } from '../lib/plugins';
import { ExportPanel } from './ExportPanel';
import { LogsPanel } from './LogsPanel';
import { ModelsPanel } from './ModelsPanel';
import { PersonaPanel } from './PersonaPanel';
import { SheetRefillDialog } from './SheetRefillDialog';
import { Select } from './Select';
import { Chips } from './Chips';
import { Segmented } from './Segmented';
import { Stepper } from './Stepper';
import { Switch } from './Switch';
import { MultiSelect } from './MultiSelect';
import { useConfirm } from './ConfirmDialog';
import { uia, UIA_IDS } from '../lib/uia';

interface Props {
  open: boolean;
  initialTab?: Tab | null;
  profiles: ModelProfile[];
  chatId: string | null;
  profileId: string;
  onProfileChange: (id: string) => void;
  onClose: () => void;
  onSavedProfile: (profile: ModelProfile) => void;
  onProfilesChanged: () => void;
  onChatRestored?: () => void;
  notify: (message: string) => void;
}

type Tab = 'models' | 'presets' | 'sheets' | 'illustration' | 'writing' | 'plugins' | 'user' | 'general' | 'usage' | 'about' | 'logs';

const tabs: { id: Tab; label: string; icon: typeof KeyRound }[] = [
  { id: 'models', label: '模型', icon: KeyRound },
  { id: 'presets', label: '预设', icon: ScrollText },
  { id: 'sheets', label: '表格', icon: Database },
  { id: 'illustration', label: '插图', icon: Palette },
  { id: 'writing', label: '写作', icon: Wand2 },
  { id: 'plugins', label: '插件', icon: Plug },
  { id: 'user', label: '人设', icon: UserRound },
  { id: 'general', label: '通用', icon: Settings2 },
  { id: 'usage', label: '用量', icon: Activity },
  { id: 'about', label: '关于', icon: Info },
  { id: 'logs', label: '日志', icon: Terminal },
];

type MediaService = { id: string; name: string; endpoint: string; model: string; size?: string; style?: string; voice?: string; vendor?: string; api?: string; workflow?: string; negative?: string; steps?: number; cfg?: number; sampler?: string };

function parseMedia(text: string | undefined): MediaService[] {
  try {
    const value = JSON.parse(text || '[]');
    return Array.isArray(value) ? value.filter((item) => item && typeof item === 'object' && typeof item.id === 'string') : [];
  } catch { return []; }
}

/** 自定义风格 → 家族归属映射表（风格库列表只回摘要，归属单独存在这个设置键里）。 */
function parsePresetFamilyMap(text: string | undefined): Record<string, ImageFamily> {
  try {
    const value = JSON.parse(text || '{}');
    if (value && typeof value === 'object' && !Array.isArray(value)) {
      const map: Record<string, ImageFamily> = {};
      for (const [key, raw] of Object.entries(value as Record<string, unknown>)) {
        const family = typeof raw === 'string' ? familyFromString(raw) : null;
        if (family) map[key] = family;
      }
      return map;
    }
  } catch { /* 映射表损坏时按未知归属处理 */ }
  return {};
}

export function SettingsCenter({ open, initialTab, profiles, chatId, profileId, onProfileChange, onClose, onSavedProfile, onProfilesChanged, onChatRestored, notify }: Props) {
  const confirm = useConfirm();
  const isMobile = useMobile();
  const [tab, setTab] = useState<Tab>('models');
  const [mobilePage, setMobilePage] = useState<Tab | null>(null);
  const [modelsKind, setModelsKind] = useState<'text' | 'image' | 'tts'>('text');
  useEffect(() => {
    if (!open) return;
    if (initialTab) {
      setTab(initialTab);
      if (isMobile) setMobilePage(initialTab);
    } else if (isMobile) {
      setMobilePage(null);
    }
  }, [open, initialTab, isMobile]);
  useBackHandler(open, () => {
    if (isMobile && mobilePage !== null) {
      setMobilePage(null);
    } else {
      onClose();
    }
  });
  const [error, setError] = useState('');
  const [settings, setSettings] = useState<Record<string, string>>({});
  const [presets, setPresets] = useState<PresetListEntry[]>([]);
  const [preset, setPreset] = useState<Preset | null>(null);
  const [presetName, setPresetName] = useState('');
  const [sheets, setSheets] = useState<SheetListEntry[]>([]);
  const [sheetName, setSheetName] = useState('');
  const [sheetDetail, setSheetDetail] = useState<Sheet[]>([]);
  const [tableData, setTableData] = useState<TableData>({});
  const [styles, setStyles] = useState<DocumentSummary[]>([]);
  const [stylePresets, setStylePresets] = useState<ImagePreset[]>([]);
  const [plugins, setPlugins] = useState<DocumentSummary[]>([]);

  const refreshSettings = useCallback(async () => {
    setSettings(await api.settingsBundle());
  }, []);

  const refreshPresets = useCallback(async () => {
    const next = await api.listPresets();
    setPresets(next);
    const active = next.find((item) => item.active) ?? next[0];
    if (active) {
      setPresetName(active.name);
      setPreset(await api.presetDetail(active.name));
    } else {
      setPresetName('');
      setPreset(null);
    }
  }, []);

  const refreshSheets = useCallback(async (keepSelected?: string) => {
    const next = await api.listSheets();
    setSheets(next);
    const target = keepSelected && next.some((item) => item.name === keepSelected) ? keepSelected : '';
    if (target) {
      setSheetName(target);
      setSheetDetail(await api.sheetDetail(target));
    } else {
      setSheetName('');
      setSheetDetail([]);
    }
  }, []);

  const refreshDocs = useCallback(async () => {
    const [nextStyles, nextPlugins, nextStylePresets] = await Promise.all([
      api.listStyles(),
      api.listPlugins(),
      api.listImageStyles().catch(() => [] as ImagePreset[]),
    ]);
    setStyles(nextStyles); setPlugins(nextPlugins); setStylePresets(nextStylePresets);
  }, []);

  useEffect(() => {
    if (!open) return;
    setError('');
    void Promise.all([refreshSettings(), refreshPresets(), refreshSheets(), refreshDocs()])
      .catch((reason) => setError(String(reason)));
  }, [open, refreshSettings, refreshPresets, refreshSheets, refreshDocs]);

  useEffect(() => {
    if (!open || tab !== 'sheets' || !chatId) return;
    void api.getTableData(chatId).then(setTableData).catch(() => setTableData({}));
  }, [open, tab, chatId]);

  const saveSetting = async (key: string, value: string | null) => {
    setSettings((current) => {
      const next = { ...current };
      if (value === null) delete next[key]; else next[key] = value;
      return next;
    });
    await api.settingSet(key, value);
    window.dispatchEvent(new CustomEvent('gorp:setting-changed', { detail: { key, value } }));
  };

  const importPreset = async () => {
    try {
      const path = await pickFile({ multiple: false, filters: [{ name: 'SillyTavern 对话补全预设', extensions: ['json'] }] });
      if (!path) return;
      const imported = await api.importPresetFile(path);
      await refreshPresets();
      setPresetName(imported.name);
      setPreset(await api.presetDetail(imported.name));
      notify(`已导入并启用预设「${imported.name}」`);
    } catch (reason) { setError(String(reason)); }
  };
  const choosePreset = async (name: string, activate: boolean) => {
    try {
      if (activate) await api.selectPreset(name);
      setPresetName(name);
      setPreset(await api.presetDetail(name));
      await refreshPresets();
    } catch (reason) { setError(String(reason)); }
  };
  const pendingTogglesRef = useRef<Map<string, Map<string, boolean>>>(new Map());
  const toggleTimerRef = useRef<number | null>(null);

  const flushPendingToggles = useCallback(async () => {
    if (toggleTimerRef.current !== null) {
      window.clearTimeout(toggleTimerRef.current);
      toggleTimerRef.current = null;
    }
    if (pendingTogglesRef.current.size === 0) return;
    const batch = [...pendingTogglesRef.current.entries()];
    pendingTogglesRef.current.clear();
    try {
      for (const [name, toggles] of batch) {
        for (const [identifier, enabled] of toggles) {
          await api.togglePresetItem(name, identifier, enabled);
        }
      }
      await refreshPresets();
    } catch (reason) {
      setError(String(reason));
      await refreshPresets().catch(() => {});
    }
  }, [refreshPresets]);

  useEffect(() => {
    if (!open && pendingTogglesRef.current.size > 0) {
      void flushPendingToggles();
    }
  }, [open, flushPendingToggles]);

  const togglePrompt = async (identifier: string, enabled: boolean) => {
    if (!preset) return;
    // Optimistic UI：先立即更新本地条目开关状态，250ms 防抖单飞落盘，避免连续点开关卡顿。
    setPreset((current) => (current ? {
      ...current,
      prompts: current.prompts.map((item) => (item.identifier === identifier ? { ...item, enabled } : item)),
    } : current));
    const toggles = pendingTogglesRef.current.get(preset.name) ?? new Map<string, boolean>();
    toggles.set(identifier, enabled);
    pendingTogglesRef.current.set(preset.name, toggles);
    if (toggleTimerRef.current !== null) window.clearTimeout(toggleTimerRef.current);
    toggleTimerRef.current = window.setTimeout(() => {
      void flushPendingToggles();
    }, 250);
  };
  const movePrompt = async (identifier: string, delta: number) => {
    if (!preset) return;
    try { setPreset(await api.movePresetItem(preset.name, identifier, delta)); }
    catch (reason) { setError(String(reason)); }
  };
  const saveSampling = async (sampling: Sampling) => {
    if (!preset) return;
    try { setPreset(await api.savePresetSampling(preset.name, sampling)); notify('预设采样参数已保存'); }
    catch (reason) { setError(String(reason)); }
  };

  const importSheets = async () => {
    try {
      const path = await pickFile({ multiple: false, filters: [{ name: '表格模板', extensions: ['json'] }] });
      if (!path) return;
      const imported = await api.importSheetsFile(path);
      setSheetName(imported.name);
      await refreshSheets();
      notify(`已导入并启用表格模板「${imported.name}」`);
    } catch (reason) { setError(String(reason)); }
  };
  const chooseSheets = async (name: string, activate: boolean) => {
    try {
      if (activate) await api.selectSheets(name);
      setSheetName(name);
      setSheetDetail(await api.sheetDetail(name));
      await refreshSheets(name);
    } catch (reason) { setError(String(reason)); }
  };
  const saveSheetLight = async (sheet: Sheet, exportConfig: SheetExport) => {
    if (!sheetName) return;
    try {
      setSheetDetail(await api.updateSheetExport(sheetName, sheet.name, exportConfig));
      notify(`「${sheet.name}」已切换为${sheetLightState({ ...sheet, export: exportConfig }).label}，已写入数据库`);
    } catch (reason) { setError(String(reason)); }
  };
  const saveSheetFrequency = async (sheet: Sheet, frequency: number) => {
    if (!sheetName) return;
    try {
      setSheetDetail(await api.updateSheetFrequency(sheetName, sheet.name, frequency));
      notify(frequency > 1 ? `「${sheet.name}」已设为每 ${frequency} 层更新` : `「${sheet.name}」已设为每层更新`);
    } catch (reason) { setError(String(reason)); }
  };

  if (!open) return null;
  const activeTab: Tab = isMobile ? (mobilePage ?? tab) : tab;
  const openModelsOn = (kind: 'text' | 'image' | 'tts') => {
    setModelsKind(kind);
    setTab('models');
    if (isMobile) setMobilePage('models');
  };
  return <div className={`settings-center${isMobile ? ' mobile-settings' : ''}`} role="dialog" aria-modal="true" {...uia(UIA_IDS.settings.root, 'Parink 设置中心')}>
    {!isMobile && (
      <aside className="settings-rail">
        <header><h1>设置中心</h1></header>
        <nav role="tablist" {...uia(UIA_IDS.settings.nav, '设置导航')}>{tabs.map(({ id, label, icon: Icon }) => <button key={id} role="tab" aria-selected={tab === id} {...uia(`${UIA_IDS.settings.tabPrefix}${id}`, label)} className={tab === id ? 'active' : ''} onClick={() => setTab(id)}><Icon size={16} /><strong>{label}</strong></button>)}</nav>
        <footer><button onClick={onClose}><X size={15} />关闭</button></footer>
      </aside>
    )}
    {isMobile && mobilePage === null ? (
      <main className="settings-main mobile-settings-root" {...uia(UIA_IDS.settings.main, '设置内容区')}>
        <header className="settings-title mobile-appbar">
          <button className="icon-button" onClick={onClose} aria-label="返回"><ChevronLeft size={20} /></button>
          <h2>设置</h2>
          <span className="mobile-appbar-spacer" />
        </header>
        <nav className="mobile-settings-list" role="tablist" {...uia(UIA_IDS.settings.nav, '设置导航')}>
          {tabs.map(({ id, label, icon: Icon }) => (
            <button
              key={id}
              role="tab"
              aria-selected={false}
              {...uia(`${UIA_IDS.settings.tabPrefix}${id}`, label)}
              className="mobile-settings-row"
              onClick={() => { setTab(id); setMobilePage(id); }}
            >
              <span className="mobile-settings-row-left"><Icon size={18} /><strong>{label}</strong></span>
              <ChevronRight size={16} />
            </button>
          ))}
        </nav>
      </main>
    ) : (
    <main className="settings-main" {...uia(UIA_IDS.settings.main, '设置内容区')}>
      <header className={`settings-title${isMobile ? ' mobile-appbar' : ''}`}>
        {isMobile && <button className="icon-button" onClick={() => setMobilePage(null)} aria-label="返回设置列表"><ChevronLeft size={20} /></button>}
        <h2>{tabs.find((item) => item.id === activeTab)?.label}</h2>
        <button className="icon-button" onClick={onClose} {...uia(UIA_IDS.settings.close, '关闭设置')}><X size={20} /></button>
      </header>
      {error && <p className="error-banner">{error}<button onClick={() => setError('')}>×</button></p>}
      {activeTab === 'models' && <ModelsPanel initialKind={modelsKind} profiles={profiles} settings={settings} saveSetting={saveSetting} notify={notify} onProfilesChanged={onProfilesChanged} onSaved={(profile) => { onSavedProfile(profile); notify('模型配置已保存'); }} />}
      {activeTab === 'presets' && <PresetsPanel presets={presets} preset={preset} presetName={presetName} onImport={importPreset} onChoose={choosePreset} onToggle={togglePrompt} onMove={movePrompt} onSampling={saveSampling} onRaw={async (raw) => { const next = await api.savePresetRaw(presetName, raw); setPreset(next); notify('原始预设 JSON 已保存'); }} onDelete={async (name) => {
        const confirmed = await confirm({
          title: '删除预设',
          message: `删除预设「${name}」？`,
          confirmLabel: '确认删除',
          tone: 'danger',
        });
        if (!confirmed) return;
        try { await api.deletePreset(name); await refreshPresets(); notify('预设已删除'); } catch (reason) { setError(String(reason)); }
      }} />}
      {activeTab === 'sheets' && <SheetsPanel list={sheets} detail={sheetDetail} selected={sheetName} chatId={chatId} tableData={tableData}
        onImport={importSheets} onChoose={chooseSheets} onBack={() => { setSheetName(''); setSheetDetail([]); }} onLight={saveSheetLight} onFrequency={saveSheetFrequency} onDelete={async (name) => {
          const confirmed = await confirm({
            title: '删除表格模板',
            message: `删除表格模板「${name}」？`,
            confirmLabel: '确认删除',
            tone: 'danger',
          });
          if (!confirmed) return;
          try { await api.deleteSheets(name); await refreshSheets(); notify('表格模板已删除'); } catch (reason) { setError(String(reason)); }
        }} onRefreshData={async () => { if (chatId) setTableData(await api.getTableData(chatId)); }} />}
      {activeTab === 'illustration' && <IllustrationPanel settings={settings} styles={styles} stylePresets={stylePresets} saveSetting={saveSetting} notify={notify}
        onOpenModels={() => openModelsOn('image')}
        onSaveStyle={async (name, data) => { try { await api.saveStyle(name, data); await refreshDocs(); notify('插图风格已保存'); } catch (reason) { setError(String(reason)); } }}
        onDeleteStyle={async (name) => { await api.deleteStyle(name); await refreshDocs(); }} />}
      {activeTab === 'writing' && <WritingPanel settings={settings} saveSetting={saveSetting} profileId={profileId} />}
      {activeTab === 'plugins' && <PluginsPanel settings={settings} saveSetting={saveSetting} plugins={plugins} profileId={profileId} notify={notify}
        onReload={refreshDocs}
        onSavePlugin={async (name, data) => { try { await api.savePlugin(name, data); await refreshDocs(); notify('插件配置已保存'); } catch (reason) { setError(String(reason)); throw reason; } }}
        onDeletePlugin={async (name) => { await api.deletePlugin(name); await refreshDocs(); }} />}
      {activeTab === 'user' && <PersonaPanel settings={settings} saveSetting={saveSetting} notify={notify} />}
      {activeTab === 'general' && <GeneralPanel settings={settings} saveSetting={saveSetting} profiles={profiles} profileId={profileId} onProfileChange={onProfileChange} onOpenModels={() => openModelsOn('text')} chatId={chatId} onChatRestored={onChatRestored} notify={notify} />}
      {activeTab === 'usage' && <UsagePanel notify={notify} />}
      {activeTab === 'about' && <AboutPanel settings={settings} saveSetting={saveSetting} notify={notify} />}
      {activeTab === 'logs' && <LogsPanel chatId={chatId} notify={notify} />}
    </main>
    )}
  </div>;
}

function PresetsPanel({ presets, preset, presetName, onImport, onChoose, onToggle, onMove, onSampling, onRaw, onDelete }: {
  presets: PresetListEntry[]; preset: Preset | null; presetName: string;
  onImport: () => void; onChoose: (name: string, activate: boolean) => void;
  onToggle: (identifier: string, enabled: boolean) => void; onMove: (identifier: string, delta: number) => void;
  onSampling: (sampling: Sampling) => void; onRaw: (raw: unknown) => Promise<void>;
  onDelete: (name: string) => void;
}) {
  const [sampling, setSampling] = useState<Sampling | null>(null);
  const [rawMode, setRawMode] = useState(false);
  const [raw, setRaw] = useState('{}');
  const [rawError, setRawError] = useState('');
  useEffect(() => { setSampling(preset?.sampling ?? null); setRaw(JSON.stringify(preset?.raw ?? {}, null, 2)); setRawError(''); }, [preset]);
  const updateSampling = (key: keyof Sampling, value: string) => {
    if (!sampling) return;
    setSampling({ ...sampling, [key]: value === '' ? null : Number(value) });
  };
  return <section className="settings-section preset-workspace">
    <div className="toolbar-row"><button onClick={onImport}><Plus size={15} />导入预设</button></div>
    <div className="preset-layout">
      <aside className="preset-list">{presets.length === 0 && <div className="empty-state"><ScrollText size={28} /><p>暂无预设，请导入 SillyTavern 对话补全预设 JSON。</p></div>}
        {presets.map((item) => <article key={item.name} className={item.name === presetName ? 'active' : ''}>
          <button className="preset-main" onClick={() => onChoose(item.name, true)}><span>{item.name}</span><small>{item.enabled}/{item.total} 条启用 · {new Date(item.updatedAt).toLocaleDateString()}</small></button>
          <div className="tiny-actions"><button onClick={() => onChoose(item.name, false)} aria-label="查看">查看</button><button onClick={() => onDelete(item.name)} aria-label="删除"><Trash2 size={13} /></button></div>
        </article>)}</aside>
      {(preset || presets.length > 0) && <div className="preset-editor">{preset ? <>
        <header className="editor-head"><div><h3>{preset.name}</h3><p>{preset.prompts.length} 条，{preset.prompts.filter((item) => item.enabled).length} 条启用。点击条目切换启用，上下按钮调整顺序。</p></div><div className="tiny-actions"><button onClick={() => setRawMode((value) => !value)}>{rawMode ? '结构化' : '原始 JSON'}</button><button onClick={() => onChoose(preset.name, true)}>设为当前</button></div></header>
        {rawMode ? <div className="raw-preset"><p className="muted small">直接编辑 SillyTavern 预设 JSON 原文（支持 regex_scripts、extensions、prompt_order 等字段），保存后将重新解析。</p><textarea className="code-editor raw" value={raw} onChange={(event) => { setRaw(event.target.value); if (rawError) setRawError(''); }} spellCheck={false} />{rawError && <p className="error-banner">{rawError}</p>}<footer className="section-actions"><button className="primary" onClick={() => { try { const parsed = JSON.parse(raw); setRawError(''); void onRaw(parsed); } catch { setRawError('JSON 语法错误，未保存'); } }}><Save size={15} />保存原始预设</button></footer></div> : <>
        <div className="prompt-list">{preset.prompts.map((item, index) => <article key={item.identifier} className={item.enabled ? 'enabled' : 'disabled'}>
          <Switch
            className="prompt-switch"
            label={`启用 ${item.name || item.identifier}`}
            checked={item.enabled}
            onChange={(next) => onToggle(item.identifier, next)}
          />
          <div className="prompt-copy"><strong>{item.name || item.identifier}</strong><small>{item.marker ? `marker · ${item.identifier}` : `position ${item.position} · depth ${item.depth} · order ${item.order}`}</small></div>
          <div className="tiny-actions"><button onClick={() => onMove(item.identifier, -1)} disabled={index === 0}><ArrowUp size={13} /></button><button onClick={() => onMove(item.identifier, 1)} disabled={index === preset.prompts.length - 1}><ArrowDown size={13} /></button></div>
        </article>)}</div>
        {sampling && <div className="sampling-card"><h4>采样参数</h4><div className="form-grid three">
          {([['temperature', '温度'], ['topP', 'Top P'], ['topK', 'Top K'], ['frequencyPenalty', '频率惩罚'], ['presencePenalty', '存在惩罚'], ['maxTokens', '最大输出']] as const).map(([key, label]) => <label key={key}>{label}<input type="number" step={key === 'topK' || key === 'maxTokens' ? 1 : 0.01} value={sampling[key] ?? ''} placeholder="跟随模型" onChange={(event) => updateSampling(key, event.target.value)} /></label>)}
        </div><footer className="section-actions"><button className="primary" onClick={() => onSampling(sampling)}><Save size={15} />保存采样</button></footer></div>}
        </>}
      </> : <div className="empty-state"><ScrollText size={32} /><h3>未选择预设</h3></div>}</div>}
    </div>
  </section>;
}

function SheetsPanel({ list, detail, selected, chatId, tableData, onImport, onChoose, onBack, onLight, onFrequency, onDelete, onRefreshData }: {
  list: SheetListEntry[]; detail: Sheet[]; selected: string; chatId: string | null;
  tableData: TableData; onImport: () => void; onChoose: (name: string, activate: boolean) => void;
  onBack: () => void;
  onLight: (sheet: Sheet, exportConfig: SheetExport) => Promise<void>;
  onFrequency: (sheet: Sheet, frequency: number) => Promise<void>;
  onDelete: (name: string) => void; onRefreshData: () => Promise<void>;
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

  return <section className="settings-section sheets-workspace">
    <div className="models-subbar">
      <button type="button" className="secondary" onClick={onBack}><ChevronLeft size={15} />返回模板列表</button>
      <strong>{selected}</strong>
      {selectedActive ? <span className="pill">启用中</span> : (
        <button type="button" className="tiny" onClick={() => onChoose(selected, true)}>设为当前启用</button>
      )}
      {chatId && <button type="button" className="secondary" style={{ marginLeft: 'auto' }} onClick={() => void onRefreshData()}><RefreshCw size={14} />刷新数据</button>}
    </div>
    <div className="sheet-editor">
      {detail.length === 0 ? <div className="empty-state"><Database size={32} /><h3>该模板暂无子表</h3></div> : detail.map((sheet) => {
        const rows = chatId ? tableData[sheet.schema?.table ?? ''] ?? [] : [];
        const light = sheetLightState(sheet, rows);
        const freqValue = sheet.frequency && sheet.frequency > 0 ? sheet.frequency : '';
        return <article key={sheet.name} className="sheet-card">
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
            {sheet.schema && sheet.schema.columns.length > 0 && <div className="sheet-column-list">{sheet.schema.columns.map((column) => <p key={column.name} className="muted">{describeColumn(column)}</p>)}</div>}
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
        </article>;
      })}
    </div>
    {refillSheet && chatId && <SheetRefillDialog chatId={chatId} sheet={refillSheet}
      rows={tableData[refillSheet.schema?.table ?? refillSheet.name] ?? []}
      onClose={() => setRefillSheet(null)}
      onSaved={() => { void onRefreshData(); }} />}
  </section>;
}

function TablePreview({ sheet, data, onLight }: {
  sheet: Sheet; data: Record<string, string>[];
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

function IllustrationPanel({ settings, styles, stylePresets, saveSetting, notify, onOpenModels, onSaveStyle, onDeleteStyle }: {
  settings: Record<string, string>; styles: DocumentSummary[]; stylePresets: ImagePreset[];
  saveSetting: (key: string, value: string | null) => Promise<void>;
  notify: (message: string) => void;
  onOpenModels: () => void;
  onSaveStyle: (name: string, data: unknown) => Promise<void>;
  onDeleteStyle: (name: string) => Promise<void>;
}) {
  const [subTab, setSubTab] = useState<'settings' | 'gallery'>('settings');
  const imageServices = parseMedia(settings.image_services);
  const [services, setServices] = useState<MediaService[]>(imageServices);
  useEffect(() => setServices(parseMedia(settings.image_services)), [settings.image_services]);

  const [backend, setBackend] = useState<ImageApi>(() => (
    imageApiFromString(settings.image_backend)
    ?? (imageServices[0] ? imageApiOf(imageServices[0]) : 'openai')
  ));
  const [backendMap, setBackendMap] = useState(() => migrateBackendSettingsFromServices(
    parseBackendSettingsMap(settings.image_backend_settings),
    imageServices,
  ));

  useEffect(() => {
    const next = migrateBackendSettingsFromServices(
      parseBackendSettingsMap(settings.image_backend_settings),
      parseMedia(settings.image_services),
    );
    setBackendMap((current) => (JSON.stringify(current) === JSON.stringify(next) ? current : next));
    const nextBackend = imageApiFromString(settings.image_backend);
    if (nextBackend) setBackend((current) => (current === nextBackend ? current : nextBackend));
  }, [settings.image_backend, settings.image_backend_settings, settings.image_services]);

  const family: ImageFamily = familyOfApi(backend);
  const promptParams = paramSetForFamily(family);
  const params = paramSetForApi(backend);
  const slot = backendMap[backend];
  const sizeOptions = ['832x1216', '1216x832', '1024x1024', '1024x1536', '1536x1024'];

  const persistBackendMap = async (next: Record<ImageApi, BackendSettings>, api: ImageApi) => {
    setBackendMap(next);
    await saveSetting('image_backend_settings', JSON.stringify(next));
    const nextServices = upsertBackendService(services, api, next[api]) as MediaService[];
    setServices(nextServices);
    await saveSetting('image_services', JSON.stringify(nextServices));
    const service = nextServices.find((item) => (item.api ? imageApiFromString(item.api) : imageApiOf(item)) === api);
    await saveSetting('image_service_id', service?.id ?? api);
    if (next[api].size) await saveSetting('illustration_size', next[api].size);
  };

  const updateSlot = async (patch: Partial<BackendSettings>) => {
    await persistBackendMap({ ...backendMap, [backend]: { ...backendMap[backend], ...patch } }, backend);
  };

  const selectService = async (serviceId: string) => {
    const chosen = services.find((item) => item.id === serviceId);
    if (!chosen) return;
    const api = imageApiFromString(chosen.api) ?? imageApiOf(chosen);
    const current = backendMap[api];
    const nextSlot: BackendSettings = {
      ...current,
      endpoint: chosen.endpoint || current.endpoint,
      model: chosen.model || current.model,
      size: chosen.size || current.size,
      style: chosen.style ?? current.style,
      workflow: chosen.workflow ?? current.workflow,
      steps: chosen.steps ?? current.steps,
      cfg: chosen.cfg ?? current.cfg,
      sampler: chosen.sampler ?? current.sampler,
    };
    const nextMap = { ...backendMap, [api]: nextSlot };
    setBackend(api);
    setBackendMap(nextMap);
    await saveSetting('image_service_id', chosen.id);
    await saveSetting('image_backend', api);
    await saveSetting('image_backend_settings', JSON.stringify(nextMap));
    if (nextSlot.size) await saveSetting('illustration_size', nextSlot.size);
  };

  const activeServiceId = settings.image_service_id
    && services.some((item) => item.id === settings.image_service_id)
    ? settings.image_service_id
    : (services.find((item) => (item.api ? imageApiFromString(item.api) : imageApiOf(item)) === backend)?.id ?? services[0]?.id ?? '');

  const familyMap = parsePresetFamilyMap(settings.image_preset_families);
  const customPresets: ImagePreset[] = stylePresets.map((item) => ({
    ...item,
    family: item.family ?? familyMap[item.name] ?? null,
  }));
  const matches = filterImagePresets(customPresets, family);
  const importInputRef = useRef<HTMLInputElement | null>(null);

  const [activePreset, setActivePreset] = useState<string | null>(
    settings.active_style && customPresets.some((item) => item.name === settings.active_style)
      ? settings.active_style
      : null,
  );
  const [styleName, setStyleName] = useState(settings.active_style ?? '');
  const [styleFamily, setStyleFamily] = useState<ImageFamily>(family);
  const initialParts = splitPositive(settings.illustration_prompt ?? '');
  const [styleFront, setStyleFront] = useState(initialParts.front);
  const [styleBack, setStyleBack] = useState(initialParts.back);
  const [styleNegative, setStyleNegative] = useState(settings.illustration_negative ?? '');

  useEffect(() => {
    const parts = splitPositive(settings.illustration_prompt ?? '');
    setStyleFront((current) => current === parts.front ? current : parts.front);
    setStyleBack((current) => current === parts.back ? current : parts.back);
    const negative = settings.illustration_negative ?? '';
    setStyleNegative((current) => current === negative ? current : negative);
    if (settings.active_style && stylePresets.some((item) => item.name === settings.active_style)) {
      setActivePreset((current) => current === settings.active_style ? current : settings.active_style);
      setStyleName((current) => current === settings.active_style ? current : settings.active_style ?? current);
    }
  }, [settings.illustration_prompt, settings.illustration_negative, settings.active_style, stylePresets]);

  const persistWorking = async (front: string, back: string, negative: string) => {
    await saveSetting('illustration_prompt', joinPositive(front, back) || null);
    await saveSetting('illustration_negative', negative.trim() || null);
  };

  const applyPreset = (preset: ImagePreset) => {
    const parts = splitPositive(preset.positive);
    setActivePreset(preset.name);
    setStyleName(preset.name);
    setStyleFront(parts.front);
    setStyleBack(parts.back);
    setStyleNegative(preset.negative);
    setStyleFamily(preset.family ?? family);
    void saveSetting('active_style', preset.name);
    void persistWorking(parts.front, parts.back, preset.negative);
    if (preset.size) {
      void saveSetting('illustration_size', preset.size);
      void updateSlot({ size: preset.size });
    }
  };

  const saveStyle = async () => {
    const name = styleName.trim() || '未命名';
    const positive = joinPositive(styleFront, styleBack);
    const previous = activePreset && activePreset !== name
      && (styles.some((item) => item.name === activePreset) || stylePresets.some((item) => item.name === activePreset))
      ? activePreset
      : null;
    await onSaveStyle(name, { prompt: positive, positive, negative: styleNegative, size: slot.size || '1024x1024', family: styleFamily });
    const nextMap = { ...familyMap, [name]: styleFamily };
    if (previous) delete nextMap[previous];
    await saveSetting('image_preset_families', JSON.stringify(nextMap));
    await saveSetting('active_style', name);
    await persistWorking(styleFront, styleBack, styleNegative);
    if (previous) await onDeleteStyle(previous);
    setActivePreset(name);
    setStyleName(name);
  };

  const exportPresets = () => {
    const selected = activePreset ? customPresets.find((item) => item.name === activePreset) : null;
    const payload = selected
      ? selected
      : customPresets.length > 0
        ? { presets: customPresets }
        : {
          name: styleName.trim() || '未命名风格',
          positive: joinPositive(styleFront, styleBack),
          negative: styleNegative,
          size: slot.size || '1024x1024',
          family: styleFamily,
        };
    const fileName = selected
      ? `gorp-style-${selected.name}.json`
      : customPresets.length > 0
        ? 'gorp-style-presets.json'
        : `gorp-style-${styleName.trim() || 'custom'}.json`;
    const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = fileName;
    link.click();
    URL.revokeObjectURL(url);
    notify(selected ? `已导出预设「${selected.name}」` : customPresets.length > 0 ? `已导出 ${customPresets.length} 个风格预设` : '已导出当前风格配置');
  };

  const importPresetsFromFile = async (file: File) => {
    try {
      const parsed = JSON.parse(await file.text()) as unknown;
      const rawList = Array.isArray(parsed)
        ? parsed
        : (parsed && typeof parsed === 'object' && Array.isArray((parsed as { presets?: unknown[] }).presets))
          ? (parsed as { presets: unknown[] }).presets
          : [parsed];
      const nextMap = { ...familyMap };
      let importedCount = 0;
      let firstPreset: ImagePreset | null = null;
      for (const entry of rawList) {
        if (!entry || typeof entry !== 'object') continue;
        const item = entry as Record<string, unknown>;
        const name = String(item.name ?? '').trim() || file.name.replace(/\.json$/i, '') || `导入预设 ${importedCount + 1}`;
        const positive = String(item.positive ?? item.prompt ?? '');
        const negative = String(item.negative ?? '');
        const size = typeof item.size === 'string' && item.size.trim() ? item.size.trim() : undefined;
        const fam = familyFromString(typeof item.family === 'string' ? item.family : null) ?? family;
        await onSaveStyle(name, { prompt: positive, positive, negative, size, family: fam });
        nextMap[name] = fam;
        if (!firstPreset) firstPreset = { name, positive, negative, size, family: fam };
        importedCount += 1;
      }
      if (importedCount === 0) {
        notify('未在 JSON 中找到有效的风格预设');
        return;
      }
      await saveSetting('image_preset_families', JSON.stringify(nextMap));
      if (firstPreset) applyPreset(firstPreset);
      notify(`已导入 ${importedCount} 个风格预设`);
    } catch (reason) {
      notify(`导入预设失败：${String(reason)}`);
    }
  };

  const selectedMatch = activePreset ? matches.find((item) => item.preset.name === activePreset) : null;

  return <div className="illustration-merged-wrap">
    <div className="illustration-subnav">
      <Segmented
        value={subTab}
        ariaLabel="插图视图"
        onChange={(v) => setSubTab(v as 'settings' | 'gallery')}
        options={[
          { value: 'settings', label: '生图设置' },
          { value: 'gallery', label: '图库' },
        ]}
      />
    </div>
    {subTab === 'gallery' ? (
      <GalleryPanel settings={settings} saveSetting={saveSetting} notify={notify} />
    ) : (
  <section className="settings-section two-column illustration-section">
    <div className="settings-form">
      <div className="toolbar-row" style={{ justifyContent: 'space-between', alignItems: 'center' }}>
        <div style={{ display: 'inline-flex', alignItems: 'center', gap: 10 }}>
          <Switch label="启用插图" checked={settings.illustration_enabled === 'true'} onChange={(checked) => void saveSetting('illustration_enabled', checked ? 'true' : 'false')} />
          <strong>启用插图</strong>
        </div>
        <button type="button" className="secondary" onClick={onOpenModels}><KeyRound size={14} />管理生图服务 →</button>
      </div>
      <label>生图模型<Select
        value={services.length > 0 ? activeServiceId : ''}
        ariaLabel="生图模型"
        onChange={(id) => { if (id) void selectService(id); }}
        options={services.length > 0
          ? services.map((service) => {
            const svcApi = imageApiFromString(service.api) ?? imageApiOf(service);
            const svcInfo = IMAGE_APIS.find((item) => item.id === svcApi) ?? IMAGE_APIS[0];
            return { value: service.id, label: `${service.name || svcInfo.label} · ${service.model || svcInfo.defaultModel}` };
          })
          : [{ value: '', label: '未配置，点「管理生图服务 →」添加' }]}
      /></label>
      <label>尺寸<Chips value={slot.size} ariaLabel="图片尺寸" onChange={(size) => void updateSlot({ size })} options={[
        ...(!sizeOptions.includes(slot.size) && slot.size ? [{ value: slot.size, label: slot.size }] : []),
        ...sizeOptions.map((item) => ({ value: item, label: item })),
      ]} /></label>
      {params.style && <label>风格<input value={slot.style ?? ''} onChange={(event) => void updateSlot({ style: event.target.value })} placeholder="留空或 vivid / natural" /></label>}
      {params.workflow && <label>工作流<textarea rows={2} value={slot.workflow ?? ''} onChange={(event) => void updateSlot({ workflow: event.target.value })} placeholder="留空使用内置工作流" /></label>}
      {params.sampling && backend === 'novelai' ? (
        <>
          <div className="form-grid three">
            <label>采样步数<input type="number" min={1} max={50} step={1} value={slot.steps ?? 28} onChange={(e) => { const v = Number(e.target.value); if (Number.isFinite(v)) void updateSlot({ steps: v }); }} /></label>
            <label>提示词引导<input type="number" min={1} max={20} step={0.1} value={slot.cfg ?? 5} onChange={(e) => { const v = Number(e.target.value); if (Number.isFinite(v)) void updateSlot({ cfg: v }); }} /></label>
            <label>采样器<Select value={slot.sampler ?? 'k_euler_ancestral'} ariaLabel="采样器" onChange={(sampler) => void updateSlot({ sampler })} options={[
              { value: 'k_euler', label: 'k_euler' },
              { value: 'k_euler_ancestral', label: 'k_euler_ancestral' },
              { value: 'k_dpmpp_2s_ancestral', label: 'k_dpmpp_2s_ancestral' },
              { value: 'k_dpmpp_2m', label: 'k_dpmpp_2m' },
              { value: 'k_dpmpp_2m_sde', label: 'k_dpmpp_2m_sde' },
              { value: 'k_dpmpp_sde', label: 'k_dpmpp_sde' },
            ]} /></label>
          </div>
          <div className="form-grid two">
            <label>引导重缩放<input type="number" min={0} max={1} step={0.05} value={slot.cfgRescale ?? 0} onChange={(e) => { const v = Number(e.target.value); if (Number.isFinite(v)) void updateSlot({ cfgRescale: v }); }} /></label>
            <label>负面预设<Segmented value={slot.ucPreset ?? 'heavy'} ariaLabel="负面预设" onChange={(val) => void updateSlot({ ucPreset: val as 'heavy' | 'light' | 'none' })} options={[
              { value: 'heavy', label: 'Heavy' },
              { value: 'light', label: 'Light' },
              { value: 'none', label: '关闭' },
            ]} /></label>
          </div>
          <div className="form-grid two">
            <label className="switch-row"><span><strong>自动质量词</strong><small>追加 very aesthetic, masterpiece, no text</small></span><Switch label="自动质量词" checked={slot.qualityToggle !== false} onChange={(checked) => void updateSlot({ qualityToggle: checked })} /></label>
            <label className="switch-row"><span><strong>Variety+</strong><small>增强构图多样性</small></span><Switch label="Variety+" checked={Boolean(slot.varietyPlus)} onChange={(checked) => void updateSlot({ varietyPlus: checked })} /></label>
          </div>
        </>
      ) : params.sampling && <div className="form-grid three">
        <label>采样步数<input type="number" min={1} max={150} step={1} value={slot.steps ?? 28} onChange={(e) => { const v = Number(e.target.value); if (Number.isFinite(v)) void updateSlot({ steps: v }); }} /></label>
        <label>CFG<input type="number" min={1} max={30} step={0.5} value={slot.cfg ?? 7} onChange={(e) => { const v = Number(e.target.value); if (Number.isFinite(v)) void updateSlot({ cfg: v }); }} /></label>
        <label>采样器<Select value={slot.sampler ?? 'euler_ancestral'} ariaLabel="采样器" onChange={(sampler) => void updateSlot({ sampler })} options={['euler_ancestral', 'euler', 'dpmpp_2m', 'dpmpp_sde', 'DDIM'].map((item) => ({ value: item, label: item }))} /></label>
      </div>}
      <div className="form-grid three">
        <label>请求间隔<Stepper value={Number(settings.illustration_queue_delay ?? 2)} min={0} max={30} step={1} unit="秒" ariaLabel="请求间隔" onChange={(v) => void saveSetting('illustration_queue_delay', String(v))} /></label>
        <label>超时等待<Stepper value={Number(settings.illustration_timeout ?? 90)} min={15} max={300} step={15} unit="秒" ariaLabel="超时等待" onChange={(v) => void saveSetting('illustration_timeout', String(v))} /></label>
        <label>失败重试<Stepper value={Number(settings.illustration_retry ?? 1)} min={0} max={5} step={1} unit="次" ariaLabel="失败重试" onChange={(v) => void saveSetting('illustration_retry', String(v))} /></label>
      </div>
      <div className="form-grid two">
        <label>前置正面提示词<textarea rows={2} value={styleFront} onChange={(event) => { const value = event.target.value; setStyleFront(value); void persistWorking(value, styleBack, styleNegative); }} placeholder={promptParams.naturalLanguage ? '加在画面描述之前：画风、镜头与整体氛围' : 'masterpiece, best quality, illustration'} /></label>
        <label>后置正面提示词<textarea rows={2} value={styleBack} onChange={(event) => { const value = event.target.value; setStyleBack(value); void persistWorking(styleFront, value, styleNegative); }} placeholder="detailed background, cinematic lighting, depth of field" /></label>
      </div>
      <label>负面提示词<textarea rows={2} value={styleNegative} onChange={(event) => { const value = event.target.value; setStyleNegative(value); void persistWorking(styleFront, styleBack, value); }} placeholder="lowres, bad anatomy, bad hands, text, watermark" /></label>
    </div>
    <div className="settings-form">
      <h3>画风预设</h3>
      <input
        ref={importInputRef}
        type="file"
        accept=".json,application/json"
        style={{ display: 'none' }}
        onChange={(event) => {
          const file = event.target.files?.[0];
          event.target.value = '';
          if (file) void importPresetsFromFile(file);
        }}
      />
      <label>选择预设<Select
        value={activePreset ?? ''}
        ariaLabel="预设"
        onChange={(value) => {
          if (!value) {
            setActivePreset(null);
            setStyleName('');
            void saveSetting('active_style', null);
            return;
          }
          const picked = customPresets.find((item) => item.name === value);
          if (picked) applyPreset(picked);
        }}
        options={[
          { value: '', label: customPresets.length ? '自定义（不套用预设）' : '暂无已保存预设，可新建或导入' },
          ...matches.map((match) => ({
            value: match.preset.name,
            label: `${match.preset.name}${match.preset.family ? ` · ${match.preset.family}` : ''}${!match.available ? '（后端不匹配）' : ''}`,
          })),
        ]}
      /></label>
      {selectedMatch && !selectedMatch.available && selectedMatch.reason && <small className="muted">{selectedMatch.reason}</small>}
      <div className="form-grid two">
        <label>预设名称<input value={styleName} onChange={(event) => setStyleName(event.target.value)} placeholder="例如：雨夜霓虹" /></label>
        <label>归属后端<Segmented value={styleFamily} ariaLabel="归属后端" onChange={(val) => setStyleFamily(val as ImageFamily)} options={[
          { value: 'novelai', label: 'NovelAI' },
          { value: 'sd', label: 'SD / ComfyUI' },
          { value: 'natural', label: '自然语言' },
        ]} /></label>
      </div>
      <div className="key-import-row">
        <button className="primary" onClick={() => void saveStyle()}><Save size={15} />保存预设</button>
        <button className="secondary" onClick={() => importInputRef.current?.click()}><Import size={14} />导入预设</button>
        <button className="secondary" onClick={exportPresets}><Download size={14} />导出预设</button>
        {activePreset && customPresets.some((item) => item.name === activePreset) && (
          <button className="tiny danger" onClick={async () => {
            const target = activePreset;
            await onDeleteStyle(target);
            setActivePreset(null);
            setStyleName('');
            await saveSetting('active_style', null);
            notify(`已删除预设「${target}」`);
          }}><Trash2 size={14} />删除</button>
        )}
      </div>
    </div>
  </section>
    )}
  </div>;
}

const stageLabels: Record<string, string> = { write: '正文', review: '评审', plan: '构思', update: '填表', image: '插图' };
const stageOrder = ['write', 'review', 'plan', 'update', 'image'];

function WritingPanel({ settings, saveSetting, profileId }: { settings: Record<string, string>; saveSetting: (key: string, value: string | null) => Promise<void>; profileId: string }) {
  const [catalog, setCatalog] = useState<WritingSkill[]>([]);
  const [enabled, setEnabled] = useState<string[]>([]);
  const [stage, setStage] = useState('write');
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [body, setBody] = useState('');
  const [showDistill, setShowDistill] = useState(false);
  const [sampleText, setSampleText] = useState('');
  const [distillRequest, setDistillRequest] = useState('');
  const [distilling, setDistilling] = useState(false);
  const [distillError, setDistillError] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');
  const load = useCallback(async () => {
    try {
      const value = await api.listWritingSkills();
      setCatalog(value.catalog);
      setEnabled(value.enabled);
    } catch (reason) { setMessage(`读取 Skill 失败：${String(reason)}`); }
  }, []);
  useEffect(() => { void load(); }, [load]);
  const save = async (nextCustom: WritingSkill[], nextEnabled: string[]) => {
    setBusy(true); setMessage('');
    try {
      await api.saveWritingSkills(nextCustom, nextEnabled);
      setEnabled(nextEnabled);
      setMessage('已保存。内置 Skill 为只读，支持按阶段启用或停用。');
    } catch (reason) { setMessage(`保存失败：${String(reason)}`); }
    finally { setBusy(false); }
  };
  const distill = async () => {
    if (!sampleText.trim()) return;
    setDistilling(true); setDistillError('');
    try {
      const skill = await api.distillWritingSkill(sampleText, distillRequest.trim() || null, stage, profileId);
      if (!name.trim()) setName(skill.name);
      setDescription(skill.description);
      setBody(skill.body);
      setShowDistill(false);
      setMessage(`已提炼「${skill.name}」，可调整后保存到本阶段。`);
    } catch (reason) { setDistillError(String(reason)); }
    finally { setDistilling(false); }
  };
  const stageSkills = catalog.filter((item) => (item.stage || 'write') === stage);
  return <section className="settings-section two-column writing-section">
    <div className="settings-form">
      <h3>阶段 Skill</h3>
      <div className="stage-tabs">{stageOrder.map((id) => <button key={id} className={stage === id ? 'active' : ''} onClick={() => setStage(id)}>{stageLabels[id]}<small>{catalog.filter((item) => (item.stage || 'write') === id).length}</small></button>)}</div>
      <MultiSelect
        className="skill-list"
        ariaLabel={`${stageLabels[stage]}阶段 Skill`}
        emptyText="当前阶段暂无 Skill。"
        values={enabled}
        options={stageSkills.map((item) => ({
          value: item.name,
          label: item.name,
          description: `${item.builtin ? '内置 · 只读' : '自定义'} · ${item.description}`,
          action: !item.builtin ? (
            <button
              type="button"
              className="tiny"
              onClick={() => void save(
                catalog.filter((entry) => entry.builtin || entry.name !== item.name),
                enabled.filter((value) => value !== item.name),
              )}
            >
              删除
            </button>
          ) : undefined,
        }))}
        onChange={(_nextVisible, changedName, checked) => {
          const next = checked
            ? [...enabled, changedName]
            : enabled.filter((value) => value !== changedName);
          void save(catalog.filter((entry) => !entry.builtin), [...new Set(next)]);
        }}
      />
      {message && <p className="key-import-note">{message}</p>}
    </div>
    <div className="settings-form">
      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <h3>添加自定义 Skill</h3>
        <button type="button" className="tiny" onClick={() => setShowDistill((v) => !v)}>样文提炼</button>
      </div>
      {showDistill && (
        <div className="diagnostic-card">
          <label>样文<textarea rows={3} value={sampleText} disabled={distilling} onChange={(event) => setSampleText(event.target.value)} placeholder="贴一段想学的文字，提炼成写作方法" /></label>
          <label>提炼侧重点（可空）<input value={distillRequest} disabled={distilling} onChange={(event) => setDistillRequest(event.target.value)} placeholder="例如：对白节奏与留白" /></label>
          {distillError && <p className="error-banner">{distillError}</p>}
          <button type="button" className="secondary" disabled={distilling || !sampleText.trim()} onClick={() => void distill()}>{distilling ? '提炼中…' : '提炼文风'}</button>
        </div>
      )}
      <div className="form-grid two"><label>名称<input value={name} onChange={(event) => setName(event.target.value)} placeholder="例如：雨夜描写" /></label><label>阶段<Select value={stage} ariaLabel="Skill 阶段" onChange={setStage} options={stageOrder.map((id) => ({ value: id, label: stageLabels[id] }))} /></label></div>
      <label>说明<input value={description} onChange={(event) => setDescription(event.target.value)} placeholder="适用场景" /></label>
      <label>正文<textarea className="code-input" rows={3} value={body} onChange={(event) => setBody(event.target.value)} placeholder="每行一条指令" /></label>
      <button className="primary" disabled={busy || !name.trim() || !body.trim()} onClick={() => void save([...catalog.filter((item) => !item.builtin && item.name !== name.trim()), { name: name.trim(), description: description.trim(), body: body.trim(), builtin: false, stage }], enabled)}><Plus size={15} />保存到本阶段</button>
      <h3>文风与阅读</h3>
      <label>默认文风提示<textarea rows={2} value={settings.writing_style ?? ''} onChange={(event) => void saveSetting('writing_style', event.target.value || null)} placeholder="例如：冷静克制、长句、环境描写优先" /></label>
      <div className="form-grid two">
        <label>每轮楼层上限<input type="number" min="1" max="20" value={settings.writing_floor_limit ?? '4'} onChange={(event) => void saveSetting('writing_floor_limit', event.target.value)} /></label>
        <label className="switch-row"><span><strong>启用审稿</strong><small>生成后复核</small></span><Switch label="启用审稿" checked={settings.writing_review === 'true'} onChange={(checked) => void saveSetting('writing_review', checked ? 'true' : 'false')} /></label>
      </div>
    </div>
  </section>;
}

function PluginsPanel({ settings, saveSetting, plugins, onSavePlugin, onDeletePlugin, onReload, profileId, notify }: {
  settings: Record<string, string>; saveSetting: (key: string, value: string | null) => Promise<void>;
  plugins: DocumentSummary[]; onSavePlugin: (name: string, data: unknown) => Promise<void>; onDeletePlugin: (name: string) => Promise<void>;
  onReload: () => Promise<void>; profileId: string; notify: (message: string) => void;
}) {
  const confirm = useConfirm();
  const [name, setName] = useState('');
  const [source, setSource] = useState(`/*@gorp {"id":"smoke-test","name":"冒烟测试","version":"1","description":"检查插件沙箱能否运行","permissions":["storage","prompt"],"hooks":["prompt"]} */
gorp.on('prompt', function (turn) {
  gorp.storage.runs = (gorp.storage.runs || 0) + 1
  gorp.toast('插件已运行 ' + gorp.storage.runs + ' 次')
  return '这是插件的提示词备注：保持角色语气。'
})
`);
  const [importUrl, setImportUrl] = useState('');
  const [importing, setImporting] = useState(false);
  const [result, setResult] = useState('');
  // enabled：true/false 来自后端文档；null = 列表摘要未回传 enabled 字段，状态未知，不写死 true。
  const [enabledMap, setEnabledMap] = useState<Record<string, boolean | null>>({});

  const hydrate = useCallback(async () => {
    for (const item of plugins) {
      const summary = item as DocumentSummary & { enabled?: boolean };
      if (typeof summary.enabled === 'boolean') {
        setEnabledMap((current) => ({ ...current, [item.id]: summary.enabled as boolean }));
        continue;
      }
      try {
        const raw = await api.readPlugin(item.id);
        const doc = typeof raw === 'string' && raw ? (JSON.parse(raw) as { enabled?: boolean } | null) : null;
        const enabledVal = doc && typeof doc.enabled === 'boolean' ? doc.enabled : null;
        setEnabledMap((current) => ({ ...current, [item.id]: enabledVal }));
      } catch {
        setEnabledMap((current) => ({ ...current, [item.id]: null }));
      }
    }
  }, [plugins]);

  useEffect(() => { void hydrate(); }, [hydrate]);

  const header = source.match(/^[\s]*\/\*@(?:parink|gorp)\s*([\s\S]*?)\*\//);
  let manifest: { id?: string; name?: string; permissions?: string[]; hooks?: string[] } = {};
  try { manifest = header ? JSON.parse(header[1]) : {}; } catch { manifest = {}; }
  const load = async (id: string) => {
    try {
      const raw = await api.readPlugin(id);
      const value = JSON.parse(raw);
      setName(id); setSource(value.source || ''); setResult('');
    } catch (reason) { setResult(String(reason)); }
  };
  const save = async () => {
    if (!manifest.id) { setResult('源码开头的 /*@gorp {...} */ 必须包含合法 id'); return; }
    const existing = enabledMap[name || manifest.id];
    // 不强制 enabled:true：已知旧状态则保留，未知则不下发 enabled 键，由后端沿用文档现值/默认值。
    const payload = existing == null ? { source } : { source, enabled: existing };
    try {
      await onSavePlugin(name || manifest.id, payload);
      setResult('已保存，将在下一轮正文生成时执行 prompt/reply 钩子。');
    } catch (reason) { setResult(String(reason)); }
  };
  const toggleEnabled = async (item: DocumentSummary, next: boolean) => {
    try {
      const updated = await api.pluginSetEnabled(item.id, next);
      const maybe = updated as (DocumentSummary & { enabled?: boolean }) | null | undefined;
      const enabledVal = maybe && typeof maybe.enabled === 'boolean' ? maybe.enabled : next;
      setEnabledMap((current) => ({ ...current, [item.id]: enabledVal }));
      await onReload();
    } catch (reason) { setResult(`切换启用状态失败：${String(reason)}`); }
  };
  const run = async () => {
    try {
      const out = await api.runPlugin(name || manifest.id || '', 'prompt', { chatId: null, messages: [] }, profileId || undefined);
      setResult(JSON.stringify(out, null, 2));
    } catch (reason) { setResult(String(reason)); }
  };
  const confirmInstallPreview = async (preview: PluginSourcePreview) => {
    const existing = plugins.some((item) => item.id === preview.id);
    const permText = preview.permissions.length ? preview.permissions.join('、') : '无特殊权限';
    const hostText = preview.hosts.length ? `\n可访问域名：${preview.hosts.join('、')}` : '';
    const toolText = preview.tools.length ? `\n提供工具：${preview.tools.join('、')}` : '';
    const cmdText = preview.commands?.length ? `\n注册命令：${preview.commands.map((c) => `/${c}`).join('、')}` : '';
    const ok = await confirm({
      title: `${existing ? '更新' : '安装'}插件「${preview.name}」v${preview.version}`,
      message: `${preview.description || '无描述'}\n\n声明权限：${permText}${hostText}${toolText}${cmdText}`,
      confirmLabel: existing ? '确认更新' : '确认安装',
    });
    if (!ok) return;
    setName(preview.id);
    setSource(preview.source);
    await onSavePlugin(preview.id, { source: preview.source, enabled: true });
    setResult(`已安装插件「${preview.name}」`);
  };
  const importPluginFromFile = async () => {
    if (typeof api.inspectPluginFile !== 'function') return;
    const picked = await pickFile({ multiple: false, filters: [{ name: 'Parink 插件脚本', extensions: ['js'] }] });
    if (typeof picked !== 'string') return;
    setImporting(true);
    try {
      const preview = await api.inspectPluginFile(picked);
      await confirmInstallPreview(preview);
    } catch (reason) {
      setResult(`导入失败：${String(reason)}`);
    } finally {
      setImporting(false);
    }
  };
  const importPluginFromUrl = async () => {
    if (typeof api.inspectPluginUrl !== 'function' || !importUrl.trim()) return;
    setImporting(true);
    try {
      const preview = await api.inspectPluginUrl(importUrl.trim());
      await confirmInstallPreview(preview);
      setImportUrl('');
    } catch (reason) {
      setResult(`下载导入失败：${String(reason)}`);
    } finally {
      setImporting(false);
    }
  };
  const [expandedPluginId, setExpandedPluginId] = useState<string | null>(null);
  const [showImport, setShowImport] = useState(false);
  const [showEditor, setShowEditor] = useState(false);

  return <section className="settings-section two-column plugins-section">
    <div className="settings-form">
      <h3>核心工具开关</h3>
      <label className="switch-row"><strong>记录表工具</strong><Switch label="记录表工具" checked={settings.plugin_sheets !== 'false'} onChange={(checked) => void saveSetting('plugin_sheets', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><strong>骰子工具</strong><Switch label="骰子工具" checked={settings.plugin_dice !== 'false'} onChange={(checked) => void saveSetting('plugin_dice', checked ? 'true' : 'false')} /></label>
      {plugins.filter((item) => item.id === WEB_SEARCH_PLUGIN_ID).map((item) => {
        const state = enabledMap[item.id];
        const expanded = expandedPluginId === item.id;
        return (
          <div key={item.id} className="plugin-collapsible-card">
            <div className="plugin-collapsible-head">
              <Switch
                className="prompt-switch"
                label={`启用 ${item.name}`}
                checked={state === true}
                onChange={(checked) => void toggleEnabled(item, checked)}
              />
              <button type="button" className="plugin-collapsible-title" onClick={() => setExpandedPluginId(expanded ? null : item.id)}>
                <strong>{item.name}</strong>
                <small>{expanded ? '收起配置' : '展开配置'}</small>
              </button>
              {expanded ? <ChevronDown size={15} className="muted" /> : <ChevronRight size={15} className="muted" />}
            </div>
            {expanded && <WebSearchPluginConfig enabled={state} notify={notify} />}
          </div>
        );
      })}
    </div>
    <div className="settings-form">
      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <h3>扩展插件</h3>
        <div className="tiny-actions">
          <button type="button" className="secondary" onClick={() => setShowImport((v) => !v)}><Plus size={14} />导入插件</button>
          <button type="button" className="secondary" onClick={() => setShowEditor((v) => !v)}>{showEditor ? '收起示例' : '插件示例'}</button>
        </div>
      </div>
      {showImport && (
        <div className="plugin-import-box">
          <div className="button-row">
            <button type="button" className="secondary" disabled={importing} onClick={() => void importPluginFromFile()}>从本地 .js 导入</button>
            <input value={importUrl} onChange={(event) => setImportUrl(event.target.value)} placeholder="https://…/plugin.js" spellCheck={false} />
            <button type="button" className="secondary" disabled={importing || !importUrl.trim()} onClick={() => void importPluginFromUrl()}>{importing ? '下载中…' : '安装'}</button>
          </div>
        </div>
      )}
      <div className="doc-list plugin-list">
        {plugins.filter((item) => item.id !== WEB_SEARCH_PLUGIN_ID).length === 0 ? (
          <div className="plugin-collapsible-card">
            <div className="plugin-collapsible-head">
              <Plug size={16} className="muted" />
              <button type="button" className="plugin-collapsible-title" onClick={() => setShowEditor((v) => !v)}>
                <strong>示例：自定义提示词钩子插件</strong>
                <small>点击查看扩展接口与示例脚本（默认未安装任何第三方插件）</small>
              </button>
              {showEditor ? <ChevronDown size={15} className="muted" /> : <ChevronRight size={15} className="muted" />}
            </div>
          </div>
        ) : plugins.filter((item) => item.id !== WEB_SEARCH_PLUGIN_ID).map((item) => {
          const state = enabledMap[item.id];
          const expanded = expandedPluginId === item.id;
          return (
            <div key={item.id} className="plugin-collapsible-card">
              <div className="plugin-collapsible-head">
                <Switch
                  className="prompt-switch"
                  label={`启用 ${item.name}`}
                  checked={state === true}
                  onChange={(checked) => void toggleEnabled(item, checked)}
                />
                <button
                  type="button"
                  className="plugin-collapsible-title"
                  onClick={() => setExpandedPluginId(expanded ? null : item.id)}
                >
                  <strong>{item.name}</strong>
                  <small>{(isBuiltinPluginId(item.id) ? '内置' : '自定义') + ' · '}{state == null ? '未知' : state ? '已启用' : '已禁用'}</small>
                </button>
                <button type="button" className="icon-button" aria-label={`删除 ${item.name}`} onClick={() => void onDeletePlugin(item.id)}><Trash2 size={13} /></button>
                {expanded ? <ChevronDown size={15} className="muted" /> : <ChevronRight size={15} className="muted" />}
              </div>
              {expanded && (
                <PluginDetailFold
                  pluginId={item.id}
                  onEditSource={() => { void load(item.id); setShowEditor(true); }}
                  notify={notify}
                />
              )}
            </div>
          );
        })}
      </div>
      {showEditor && (
        <div className="plugin-editor-fold">
          <label>插件名<input value={name} onChange={(event) => setName(event.target.value)} placeholder="默认取清单 id" /></label>
          <label>插件源码<textarea className="code-input" rows={7} value={source} onChange={(event) => setSource(event.target.value)} spellCheck={false} /></label>
          <p className="muted">清单：{manifest.name || '未识别'} · id={manifest.id || '缺失'} · 权限={manifest.permissions?.join('、') || '无'} · 钩子={manifest.hooks?.join('、') || '无'}</p>
          <div className="button-row"><button className="primary" onClick={() => void save()}><Save size={15} />保存插件</button><button className="secondary" onClick={() => void run()}><Activity size={15} />运行一次</button></div>
        </div>
      )}
      {result && <pre className="code-output">{result}</pre>}
    </div>
  </section>;
}

function PluginDetailFold({
  pluginId,
  onEditSource,
  notify,
}: {
  pluginId: string;
  onEditSource: () => void;
  notify: (message: string) => void;
}) {
  const [configBundle, setConfigBundle] = useState<import('../types').PluginConfigBundle | null>(null);
  const [values, setValues] = useState<Record<string, unknown>>({});
  const [contrib, setContrib] = useState<import('../types').PluginContributionBundle | null>(null);
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    let alive = true;
    if (typeof api.readPluginConfig === 'function') {
      void api.readPluginConfig(pluginId)
        .then((bundle) => {
          if (!alive) return;
          setConfigBundle(bundle);
          setValues(bundle.values || {});
        })
        .catch(() => undefined);
    }
    if (typeof api.listPluginContributions === 'function') {
      void api.listPluginContributions()
        .then((list) => {
          if (!alive) return;
          setContrib(list.find((item) => item.pluginId === pluginId) ?? null);
        })
        .catch(() => undefined);
    }
    return () => { alive = false; };
  }, [pluginId]);

  const slotEntries: Array<{ key: string; label: string; count: number }> = contrib
    ? [
        { key: 'composerActions', label: '输入框胶囊', count: contrib.contributes.composerActions.length },
        { key: 'composerStrip', label: '输入框状态条', count: contrib.contributes.composerStrip.length },
        { key: 'composerTools', label: '加号工具栏', count: contrib.contributes.composerTools.length },
        { key: 'messageActions', label: '消息菜单项', count: contrib.contributes.messageActions.length },
        { key: 'sessionActions', label: '对话详情操作', count: contrib.contributes.sessionActions.length },
        { key: 'turnNote', label: '楼层尾注', count: contrib.contributes.turnNote.length },
        { key: 'panels', label: '交互面板', count: contrib.contributes.panels.length },
      ].filter((s) => s.count > 0)
    : [];

  const toggleSlot = async (slotKey: string, enabled: boolean) => {
    if (typeof api.setPluginSlotEnabled !== 'function') return;
    try {
      const disabledSlots = await api.setPluginSlotEnabled(pluginId, slotKey, enabled);
      setContrib((cur) => (cur ? { ...cur, disabledSlots } : cur));
    } catch (err) {
      notify(`切换插槽失败：${String(err)}`);
    }
  };

  const saveConfig = async () => {
    if (typeof api.savePluginConfig !== 'function') return;
    setSaving(true);
    try {
      const updated = await api.savePluginConfig(pluginId, values);
      setConfigBundle(updated);
      setValues(updated.values || {});
      notify('插件配置已保存');
    } catch (err) {
      notify(`保存失败：${String(err)}`);
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="plugin-detail-fold">
      {slotEntries.length > 0 && (
        <div className="plugin-slot-switches">
          <small className="muted">界面插槽开关</small>
          {slotEntries.map((slot) => {
            const on = !contrib?.disabledSlots.includes(slot.key);
            return (
              <label key={slot.key} className="switch-row">
                <span>{slot.label}（{slot.count}）</span>
                <Switch
                  label={slot.label}
                  checked={on}
                  onChange={(next) => void toggleSlot(slot.key, next)}
                />
              </label>
            );
          })}
        </div>
      )}
      {configBundle && configBundle.schema.length > 0 && (
        <div className="plugin-config-form">
          <small className="muted">插件配置</small>
          {configBundle.schema.map((field) => {
            const cur = values[field.key];
            if (field.type === 'toggle') {
              return (
                <label key={field.key} className="switch-row">
                  <span>{field.label}</span>
                  <Switch
                    label={field.label}
                    checked={Boolean(cur)}
                    onChange={(next) => setValues((prev) => ({ ...prev, [field.key]: next }))}
                  />
                </label>
              );
            }
            if (field.type === 'select' && field.options?.length) {
              return (
                <label key={field.key}>
                  {field.label}
                  <Select
                    ariaLabel={field.label}
                    value={String(cur ?? field.options[0])}
                    onChange={(next) => setValues((prev) => ({ ...prev, [field.key]: next }))}
                    options={field.options.map((opt) => ({ value: opt, label: opt }))}
                  />
                </label>
              );
            }
            if (field.type === 'number') {
              return (
                <label key={field.key}>
                  {field.label}
                  <input
                    type="number"
                    value={typeof cur === 'number' ? cur : Number(cur ?? 0)}
                    onChange={(e) => setValues((prev) => ({ ...prev, [field.key]: Number(e.target.value) }))}
                  />
                </label>
              );
            }
            if (field.type === 'textarea') {
              return (
                <label key={field.key}>
                  {field.label}
                  <textarea
                    rows={3}
                    value={String(cur ?? '')}
                    onChange={(e) => setValues((prev) => ({ ...prev, [field.key]: e.target.value }))}
                  />
                </label>
              );
            }
            return (
              <label key={field.key}>
                {field.label}
                <input
                  value={String(cur ?? '')}
                  onChange={(e) => setValues((prev) => ({ ...prev, [field.key]: e.target.value }))}
                />
              </label>
            );
          })}
          <button type="button" className="primary" disabled={saving} onClick={() => void saveConfig()}>
            <Save size={14} />{saving ? '保存中…' : '保存配置'}
          </button>
        </div>
      )}
      <div className="button-row">
        <button type="button" className="secondary" onClick={onEditSource}>编辑源码</button>
      </div>
    </div>
  );
}

function WebSearchPluginConfig({ enabled, notify }: { enabled: boolean | null; notify: (message: string) => void }) {
  const [endpoint, setEndpoint] = useState('');
  const [apiKey, setApiKey] = useState('');
  const [maxResults, setMaxResults] = useState('8');
  const [region, setRegion] = useState('zh-CN');
  const [timeoutSecs, setTimeoutSecs] = useState('20');
  const [keyPresent, setKeyPresent] = useState(false);
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [testResult, setTestResult] = useState('');
  const [testOk, setTestOk] = useState(false);

  const load = useCallback(async () => {
    try {
      const config = await api.webSearchConfig();
      setEndpoint(config.endpoint);
      setMaxResults(String(config.maxResults));
      setRegion(config.region);
      setTimeoutSecs(String(config.timeoutSecs));
      setKeyPresent(config.keyPresent);
    } catch { /* 读取失败时保留空表单默认值 */ }
  }, []);

  useEffect(() => { void load(); }, [load, enabled]);

  const save = async () => {
    setSaving(true);
    setTestResult('');
    try {
      const next = await api.webSearchSaveConfig({
        endpoint: endpoint.trim(),
        maxResults: Number(maxResults),
        region: region.trim(),
        timeoutSecs: Number(timeoutSecs),
        apiKey: apiKey.trim() || undefined,
      });
      setKeyPresent(next.keyPresent);
      setApiKey('');
      notify('联网搜索配置已保存');
    } catch (reason) { setTestOk(false); setTestResult(String(reason)); }
    finally { setSaving(false); }
  };

  const test = async () => {
    setTesting(true);
    setTestResult('');
    try {
      const message = await api.webSearchTest();
      setTestOk(true);
      setTestResult(message);
    } catch (reason) { setTestOk(false); setTestResult(String(reason)); }
    finally { setTesting(false); }
  };

  return <div className="web-search-config">
    <label>检索服务地址<input value={endpoint} onChange={(event) => setEndpoint(event.target.value)} placeholder="留空使用内置 DuckDuckGo 检索" /></label>
    <label>API Key<input type="password" value={apiKey} onChange={(event) => setApiKey(event.target.value)} placeholder={keyPresent ? '已保存 Key；留空不改动' : '留空不保存 Key'} /></label>
    <div className="form-grid two">
      <label>结果条数上限<Stepper min={1} max={10} step={1} unit="条" ariaLabel="结果条数上限" value={Number(maxResults) || 5} onChange={(val) => setMaxResults(String(val))} /></label>
      <label>语言 / 区域<input value={region} onChange={(event) => setRegion(event.target.value)} placeholder="zh-CN" /></label>
    </div>
    <label>超时（秒）<Stepper min={3} max={60} step={3} unit="秒" ariaLabel="超时（秒）" value={Number(timeoutSecs) || 12} onChange={(val) => setTimeoutSecs(String(val))} /></label>
    <div className="button-row">
      <button className="primary" disabled={saving || testing} onClick={() => void save()}><Save size={15} />保存配置</button>
      <button className="secondary" disabled={saving || testing} onClick={() => void test()}><Activity size={15} />测试连接</button>
    </div>
    {testResult && <p className={testOk ? 'muted' : 'error-banner'}>{testResult}</p>}
  </div>;
}

function GeneralPanel({ settings, saveSetting, profiles, profileId, onProfileChange, onOpenModels, chatId, onChatRestored, notify }: {
  settings: Record<string, string>; saveSetting: (key: string, value: string | null) => Promise<void>;
  profiles: ModelProfile[]; profileId: string; onProfileChange: (id: string) => void; onOpenModels: () => void;
  chatId: string | null; onChatRestored?: () => void; notify: (message: string) => void;
}) {
  const confirm = useConfirm();
  const ttsServices = parseMedia(settings.tts_services);
  const [snapshots, setSnapshots] = useState<RollbackSnapshotSummary[]>([]);
  const [restoringId, setRestoringId] = useState<string | null>(null);
  const refreshSnapshots = useCallback(() => {
    if (!chatId || typeof api.listRollbackSnapshots !== 'function') { setSnapshots([]); return; }
    void api.listRollbackSnapshots(chatId).then(setSnapshots).catch(() => setSnapshots([]));
  }, [chatId]);
  useEffect(() => { refreshSnapshots(); }, [refreshSnapshots]);
  const restore = async (snap: RollbackSnapshotSummary) => {
    if (!chatId) return;
    const ok = await confirm({
      title: '恢复回溯前状态',
      message: `将恢复至回溯前的 ${snap.beforeMessageCount} 条消息与对应表格快照（覆盖当前状态）。是否继续？`,
      confirmLabel: '确认恢复',
    });
    if (!ok) return;
    setRestoringId(snap.id);
    try {
      const count = await api.restoreRollbackSnapshot(chatId, snap.id);
      notify(`已恢复回溯前状态（${count} 条消息与表格快照）`);
      refreshSnapshots();
      onChatRestored?.();
    } catch (reason) {
      notify(`恢复失败：${String(reason)}`);
    } finally {
      setRestoringId(null);
    }
  };
  return <section className="settings-section two-column">
    <div className="settings-form">
      <div className="unified-route-bar">
        <span><strong>模型与服务</strong></span>
        <button type="button" className="secondary" onClick={onOpenModels}><KeyRound size={14} />管理模型与 Key →</button>
      </div>
      <label>默认对话模型<Select value={profileId} ariaLabel="默认对话模型" onChange={(next) => { onProfileChange(next); void saveSetting('default_profile_id', next || null); }} options={[
        { value: '', label: '未配置' },
        ...profiles.map((item) => ({ value: item.id, label: `${item.serviceName ? `${item.serviceName} · ` : ''}${item.model || item.name}` })),
      ]} /></label>
      {ttsServices.length > 0 && <label>默认语音服务<Select value={settings.tts_service_id ?? ttsServices[0]?.id ?? ''} ariaLabel="默认语音服务" onChange={(next) => void saveSetting('tts_service_id', next || null)} options={ttsServices.map((service) => ({ value: service.id, label: `${service.name} · ${service.model}` }))} /></label>}
      <label className="switch-row"><span><strong>导出 EPUB 压缩图片</strong><small>默认开启：去除 PNG 元数据并压缩体积</small></span><Switch label="导出 EPUB 压缩图片" checked={settings.epub_compress_images !== 'false'} onChange={(checked) => void saveSetting('epub_compress_images', checked ? 'true' : 'false')} /></label>
      <label>主题<Segmented value={settings.theme ?? 'light'} ariaLabel="主题" onChange={(val) => { const mode = val as 'dark' | 'light' | 'system'; watchTheme(mode); void saveSetting('theme', mode); }} options={[
        { value: 'light', label: '纸韵浅色' },
        { value: 'dark', label: '松墨深色' },
        { value: 'system', label: '跟随系统' },
      ]} /></label>
      <div className="form-grid two">
        <label>正文字号<Stepper min={12} max={24} step={1} unit="px" ariaLabel="正文字号" value={Number(settings.reading_font_size ?? 16) || 16} onChange={(val) => void saveSetting('reading_font_size', String(val))} /></label>
        <label>行高<Chips ariaLabel="行高" value={settings.reading_line_height ?? '1.7'} onChange={(val) => void saveSetting('reading_line_height', val)} options={[
          { value: '1.5', label: '1.5' },
          { value: '1.7', label: '1.7' },
          { value: '1.95', label: '1.95' },
        ]} /></label>
      </div>
    </div>
    <div className="settings-form">
      <label className="switch-row"><strong>宋体 / 衬线字体</strong><Switch label="宋体 / 衬线字体" checked={settings.reading_serif === 'true'} onChange={(checked) => void saveSetting('reading_serif', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><strong>流式输出</strong><Switch label="流式输出" checked={settings.streaming !== 'false'} onChange={(checked) => void saveSetting('streaming', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><strong>发送时自动滚动到底部</strong><Switch label="发送时自动滚动到底部" checked={settings.auto_scroll !== 'false'} onChange={(checked) => void saveSetting('auto_scroll', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><strong>MVU 变量</strong><Switch label="MVU 变量" checked={settings.mvu_enabled !== 'false'} onChange={(checked) => void saveSetting('mvu_enabled', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><strong>记录表</strong><Switch label="记录表" checked={settings.table_enabled !== 'false'} onChange={(checked) => void saveSetting('table_enabled', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><strong>显示掷骰结果</strong><Switch label="显示掷骰结果" checked={settings.show_dice_outcome !== 'false'} onChange={(checked) => void saveSetting('show_dice_outcome', checked ? 'true' : 'false')} /></label>
      {chatId && (
        <div className="diagnostic-card" style={{ marginTop: 8 }}>
          <h4>回溯恢复（最多 3 次）</h4>
          {snapshots.length === 0 ? (
            <p className="muted small">当前对话暂无回溯记录</p>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
              {snapshots.map((snap) => (
                <div key={snap.id} style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, padding: '6px 8px', borderRadius: 8, background: 'var(--bg-subtle, rgba(0,0,0,0.03))' }}>
                  <div style={{ minWidth: 0, flex: 1 }}>
                    <div style={{ fontSize: 12, fontWeight: 600 }}>
                      回溯至 #{snap.keepThroughSeq}（原 {snap.beforeMessageCount} → {snap.afterMessageCount} 条）
                    </div>
                    <div className="muted small" style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {new Date(snap.createdAt).toLocaleTimeString()} · {snap.preview || '无预览'}
                    </div>
                  </div>
                  <button type="button" className="secondary" disabled={restoringId === snap.id} onClick={() => void restore(snap)}>
                    <RefreshCw size={12} className={restoringId === snap.id ? 'spin' : undefined} />恢复
                  </button>
                </div>
              ))}
            </div>
          )}
        </div>
      )}
    </div>
  </section>;
}

function AboutPanel({ settings, saveSetting, notify }: { settings: Record<string, string>; saveSetting: (key: string, value: string | null) => Promise<void>; notify: (message: string) => void }) {
  const confirm = useConfirm();
  // 兜底值来自 tauri.conf.json（构建时注入），Tauri 窗口里再被 getVersion() 覆盖成安装包实际版本。
  const [version, setVersion] = useState(APP_VERSION);
  const [updateInfo, setUpdateInfo] = useState<UpdateCheckResult | null>(null);
  const [checking, setChecking] = useState(false);
  const [message, setMessage] = useState('');
  const autoCheck = settings.auto_check_update !== 'false';
  useEffect(() => { void getVersion().then(setVersion).catch(() => {}); }, []);
  const exportBackup = async () => {
    const path = await saveDialog({ defaultPath: `Parink-${new Date().toISOString().slice(0, 10)}.zip`, filters: [{ name: 'Parink 全量备份（Windows / Android 通用）', extensions: ['zip'] }] });
    if (!path) return;
    try { const bytes = await api.exportBackup(path); notify(`全量备份已导出（${(bytes / 1024).toFixed(1)} KB），包含角色卡、对话、插图与配置`); }
    catch (reason) { notify(`备份失败：${String(reason)}`); }
  };
  const restoreBackup = async () => {
    const path = await pickFile({ multiple: false, filters: [{ name: 'Parink 全量备份（Windows / Android 通用）', extensions: ['zip', 'gorpbackup'] }] });
    if (!path) return;
    const confirmed = await confirm({
      title: '恢复全量备份',
      message: '恢复全量备份将覆盖当前角色卡、对话、插图、预设、表格、记忆与模型配置。支持恢复 Windows / Android 导出的 .zip 备份包，是否继续？',
      confirmLabel: '确认恢复',
      tone: 'danger',
    });
    if (!confirmed) return;
    try { await api.restoreBackup(path); notify('恢复完成（旧数据已备份至 rollback 目录），正在重新载入…'); setTimeout(() => window.location.reload(), 900); }
    catch (reason) { notify(`恢复失败：${String(reason)}`); }
  };
  const checkUpdate = async () => {
    setChecking(true); setMessage('');
    try {
      const result = await checkGithubUpdate(version);
      setUpdateInfo(result);
      setMessage(
        result.hasUpdate
          ? `发现新版本 v${result.latestVersion}${result.assetName ? `（${result.assetName}）` : ''}`
          : `已是最新版本（v${version}）。`,
      );
    } catch (reason) { setMessage(`检查更新失败：${String(reason)}`); }
    finally { setChecking(false); }
  };
  return <section className="settings-section two-column about-section">
    <div className="settings-form">
      <div className="about-hero"><h2>Parink</h2><p className="about-version mono">v{version}{updateInfo?.latestVersion && updateInfo.hasUpdate ? ` → v${updateInfo.latestVersion}` : ''}</p></div>
      <div className="diagnostic-card">
        <h4>更新检查</h4>
        <div className="backup-actions">
          <button onClick={() => void checkUpdate()} disabled={checking}>{checking ? <RefreshCw size={14} className="spin" /> : <RefreshCw size={14} />}{checking ? '检查中…' : '检查更新'}</button>
          {updateInfo?.hasUpdate && updateInfo.downloadUrl && (
            <button className="primary" onClick={() => void window.open(updateInfo.downloadUrl!, '_blank')}><Download size={14} />下载安装包</button>
          )}
          <button onClick={() => void window.open(updateInfo?.releaseUrl || RELEASES_PAGE_URL, '_blank')}>打开发布页</button>
        </div>
        <label className="switch-row" style={{ marginTop: 10 }}>
          <span>启动时自动检查更新</span>
          <Switch checked={autoCheck} onChange={(v) => void saveSetting('auto_check_update', v ? 'true' : 'false')} label="启动时自动检查更新" />
        </label>
        {message && <p className="key-import-note">{message}</p>}
        {updateInfo?.hasUpdate && updateInfo.notes && (
          <pre className="logs-pre mono" style={{ marginTop: 6, maxHeight: 140 }}>{updateInfo.notes}</pre>
        )}
      </div>
      <div className="diagnostic-card">
        <h4>运行信息</h4>
        <p>核心：Rust / SQLite WAL</p>
        <div className="backup-actions">
          <button className="secondary" onClick={() => void api.dataDirectory().then((path) => notify(`数据目录：${path}`)).catch((reason) => notify(String(reason)))}>
            <RefreshCw size={14} />查看数据目录
          </button>
        </div>
      </div>
    </div>
    <div className="settings-form">
      <h3>备份与导出</h3>
      <div className="backup-actions">
        <button onClick={() => void exportBackup()}><Save size={14} />导出全量备份</button>
        <button onClick={() => void restoreBackup()}><RefreshCw size={14} />导入并恢复（全量/分项）</button>
      </div>
      <ExportPanel notify={notify} embedded />
    </div>
  </section>;
}

function GalleryPanel({ settings, saveSetting, notify }: { settings: Record<string, string>; saveSetting: (key: string, value: string | null) => Promise<void>; notify: (message: string) => void }) {
  const confirm = useConfirm();
  const [items, setItems] = useState<DocumentSummary[]>([]);
  const [groups, setGroups] = useState<GalleryGroup[]>([]);
  const [prompt, setPrompt] = useState('');
  const [busy, setBusy] = useState(false);
  const [lightbox, setLightbox] = useState<{ chatId: string; id: string; source: string; prompt: string } | null>(null);
  const imageServices = parseMedia(settings.image_services);
  const selectedImage = imageServices.find((service) => service.id === (settings.image_service_id ?? imageServices[0]?.id)) ?? imageServices[0];

  const reloadIndependent = async () => { setItems(await api.listGallery()); };
  const reloadGroups = async () => { setGroups(await api.listAllIllustrations()); };

  useEffect(() => {
    void reloadIndependent().catch((reason) => notify(String(reason)));
    void reloadGroups().catch((reason) => notify(String(reason)));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const generate = async () => {
    if (!prompt.trim()) return;
    setBusy(true);
    try {
      const item = await api.generateImage(prompt.trim());
      await reloadIndependent(); setPrompt(''); notify(`已生成「${item.name}」`);
    } catch (reason) { notify(`图片生成失败：${String(reason)}`); }
    finally { setBusy(false); }
  };
  const openIllustration = async (group: GalleryGroup, record: Illustration) => {
    try {
      const source = await api.illustrationData(group.chatId, record.id);
      setLightbox({ chatId: group.chatId, id: record.id, source, prompt: record.prompt });
    } catch (reason) { notify(`打开插图失败：${String(reason)}`); }
  };
  const deleteIllustration = async (chatId: string, id: string) => {
    const confirmed = await confirm({
      title: '删除对话插图',
      message: '删除这张插图？删除后无法从本地恢复。',
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    try {
      await api.deleteIllustration(chatId, id);
      if (lightbox?.id === id) setLightbox(null);
      await reloadGroups();
    } catch (reason) { notify(`删除插图失败：${String(reason)}`); }
  };
  const deleteIndependent = async (item: DocumentSummary) => {
    const confirmed = await confirm({
      title: '删除生成图',
      message: `删除「${item.name}」？删除后无法从本地恢复。`,
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    try {
      await api.deleteImage(item.id);
      await reloadIndependent();
    } catch (reason) { notify(`删除图片失败：${String(reason)}`); }
  };

  const totalGrouped = groups.reduce((sum, group) => sum + group.illustrations.length, 0);
  return <section className="settings-section gallery-section">
    <div className="gallery-config">
      <label>图片服务<Select value={settings.image_service_id ?? imageServices[0]?.id ?? ''} ariaLabel="图片服务" onChange={(val) => void saveSetting('image_service_id', val || null)} options={[
        { value: '', label: '使用模型页默认服务' },
        ...imageServices.map((service) => ({ value: service.id, label: `${service.name} · ${service.model}` })),
      ]} /></label>
      <p className="security-note">当前服务：<code>{selectedImage ? `${selectedImage.name} · ${selectedImage.model}` : '未登记'}</code>；风格：<code>{selectedImage?.style || '未设置'}</code>；尺寸：<code>{selectedImage?.size || '默认'}</code>。</p>
      <div className="gallery-composer"><textarea rows={3} value={prompt} onChange={(event) => setPrompt(event.target.value)} placeholder="描述画面主体、场景、构图与光线。" /><button className="primary" disabled={busy || !prompt.trim()} onClick={() => void generate()}>{busy ? <RefreshCw size={14} className="spin" /> : <Sparkles size={14} />}{busy ? '生成中…' : '生成并入库'}</button></div>
    </div>
    <h3 style={{ margin: '18px 0 0' }}>独立生成图（{items.length}）</h3>
    {items.length === 0 ? <p className="muted">暂无独立生成图</p> : <div className="gallery-grid">{items.map((item) => <GalleryCard key={item.id} item={item} onDelete={() => deleteIndependent(item)} />)}</div>}
    <h3 style={{ margin: '18px 0 0' }}>对话插图（{totalGrouped}）</h3>
    {groups.length === 0 ? <div className="empty-state"><GalleryVerticalEnd size={36} /><h3>暂无对话插图</h3></div> : groups.map((group) => (
      <div key={group.chatId} className="diagnostic-card">
        <header style={{ display: 'flex', justifyContent: 'space-between', gap: 12, alignItems: 'baseline' }}>
          <strong>{group.chatTitle || '未命名对话'}</strong>
          <small>{group.cardName || '未关联角色卡'} · {group.illustrations.length} 张</small>
        </header>
        <div className="gallery-grid" style={{ marginTop: 10 }}>{group.illustrations.map((record) => <GroupIllustrationThumb key={record.id} group={group} record={record} onPick={() => void openIllustration(group, record)} onDelete={() => void deleteIllustration(group.chatId, record.id)} />)}</div>
      </div>
    ))}
    {lightbox && <div className="modal-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) setLightbox(null); }}>
      <section style={{ display: 'flex', flexDirection: 'column', gap: 10, maxWidth: 'min(720px, calc(100vw - 80px))', background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: 14 }}>
        <img src={lightbox.source} alt={lightbox.prompt} style={{ maxWidth: '100%', borderRadius: 8 }} />
        <p className="muted" style={{ margin: 0 }}>{lightbox.prompt || '无提示词'}</p>
        <div className="gallery-actions">
          <button onClick={() => void navigator.clipboard.writeText(lightbox.prompt)}>复制提示</button>
          <button onClick={() => void deleteIllustration(lightbox.chatId, lightbox.id)}>删除</button>
          <button onClick={() => setLightbox(null)}>关闭</button>
        </div>
      </section>
    </div>}
  </section>;
}

function GroupIllustrationThumb({ group, record, onPick, onDelete }: { group: GalleryGroup; record: Illustration; onPick: () => void; onDelete: () => void }) {
  const [source, setSource] = useState('');
  useEffect(() => {
    let alive = true;
    void api.illustrationData(group.chatId, record.id).then((data) => { if (alive) setSource(data); }).catch(() => { if (alive) setSource(''); });
    return () => { alive = false; };
  }, [group.chatId, record.id]);
  return <article>
    <div className="gallery-image" onClick={onPick} style={{ cursor: 'pointer' }}>{source ? <img src={source} alt={record.prompt} loading="lazy" /> : <div className="gallery-placeholder"><Sparkles size={24} /></div>}</div>
    <small>{record.model || '—'}{record.floor != null ? ` · 第 ${record.floor} 楼` : ''}</small>
    <div className="gallery-actions"><button onClick={onPick}>查看大图</button><button onClick={onDelete}>删除</button></div>
  </article>;
}

function GalleryCard({ item, onDelete }: { item: DocumentSummary; onDelete: () => Promise<void> }) {
  const [source, setSource] = useState('');
  useEffect(() => {
    let alive = true;
    void api.imageData(item.id).then((data) => { if (alive) setSource(data); }).catch(() => { if (alive) setSource(''); });
    return () => { alive = false; };
  }, [item.id]);
  return <article><div className="gallery-image">{source ? <img src={source} alt={item.name} loading="lazy" /> : <div className="gallery-placeholder"><Sparkles size={24} /></div>}</div><strong>{item.name}</strong><small>{new Date(item.updatedAt).toLocaleString()}</small><div className="gallery-actions"><button onClick={() => void navigator.clipboard.writeText(item.name)}>复制提示</button><button onClick={() => void onDelete()}>删除</button></div></article>;
}

function UsagePanel({ notify }: { notify: (message: string) => void }) {
  const [summary, setSummary] = useState<UsageSummary | null>(null);
  const [loading, setLoading] = useState(false);
  const load = useCallback(async () => {
    setLoading(true);
    try {
      setSummary(await api.usageStats());
    } catch (reason) {
      notify(`用量读取失败：${String(reason)}`);
    } finally {
      setLoading(false);
    }
  }, [notify]);
  useEffect(() => { void load(); }, [load]);
  const totals = summary?.totals;
  const stats = summary ? summarizeUsage(summary) : null;
  const formattedCost = stats ? formatCostUsd(stats.estimatedCostUsd) : '';
  return <section className="settings-section">
    <div className="toolbar-row"><button onClick={() => void load()}>{loading ? <RefreshCw size={15} className="spin" /> : <RefreshCw size={15} />}刷新</button></div>
    {!summary || summary.rounds.length === 0 || !stats ? <div className="empty-state"><Activity size={32} /><h3>暂无用量记录</h3></div> : <>
      <dl className="run-details">
        <div><dt>调用次数</dt><dd>{totals?.calls ?? 0}</dd></div>
        <div><dt>输入 tokens</dt><dd>{totals?.inputTokens ?? 0}</dd></div>
        <div><dt>缓存 tokens</dt><dd>{totals?.cachedTokens ?? 0}（命中 {stats.cacheHitPct}%）</dd></div>
        <div><dt>输出 tokens</dt><dd>{totals?.outputTokens ?? 0}</dd></div>
        <div><dt>工具调用次数</dt><dd>{totals?.toolCalls ?? 0}</dd></div>
        <div><dt>平均首字</dt><dd>{stats.firstTokenMillis}ms</dd></div>
        <div><dt>总耗时</dt><dd>{((totals?.millis ?? 0) / 1000).toFixed(1)}s</dd></div>
        <div><dt>估算费用</dt><dd>{formattedCost || '—'}</dd></div>
      </dl>
      {stats.stages.length > 0 && (
        <div className="usage-stages-panel">
          <div className="usage-stage-bar" role="img" aria-label="阶段耗时占比条">
            {stats.stages.map((st) => (
              <span
                key={st.stage}
                style={{ width: `${Math.max(4, st.sharePct)}%`, background: stageColor(st.stage) }}
                title={`${usageStageLabel(st.stage)} · ${(st.millis / 1000).toFixed(1)}s (${st.sharePct}%)`}
              />
            ))}
          </div>
          <div className="usage-stage-legend">
            {stats.stages.map((st) => (
              <span key={st.stage} className="usage-stage-pill">
                <i style={{ background: stageColor(st.stage) }} />
                {usageStageLabel(st.stage)} · {st.calls} 次 · {(st.millis / 1000).toFixed(1)}s ({st.sharePct}%)
                {st.costUsd > 0 ? ` · ${formatCostUsd(st.costUsd)}` : ''}
              </span>
            ))}
          </div>
        </div>
      )}
      <div className="usage-rounds">
        {summary.rounds.slice(-12).reverse().map((record, index) => (
          <div className="usage-row" key={`${record.at}-${index}`}>
            <span className="usage-stage">{usageStageLabel(record.stage) || stageLabels[record.stage] || record.stage}</span>
            <span className="usage-model">{record.model || '—'}</span>
            <span className="usage-tokens">
              {record.inputTokens} → {record.outputTokens} · {record.millis}ms · 首字 {record.firstTokenMillis}ms
              {record.toolCalls ? ` · 工具 ${record.toolCalls}` : ''}
              {record.costUsd ? ` · ${formatCostUsd(record.costUsd)}` : ''}
            </span>
          </div>
        ))}
      </div>
    </>}
  </section>;
}
