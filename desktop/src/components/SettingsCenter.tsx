import { Fragment, useCallback, useEffect, useRef, useState } from 'react';
import { getVersion } from '@tauri-apps/api/app';
import { open as pickFile, save as saveDialog } from '@tauri-apps/plugin-dialog';
import {
  Database, Download, GalleryVerticalEnd, Import, Info, KeyRound, Palette, Plug, Plus, RefreshCw, Save, Activity,
  ScrollText, Settings2, Sparkles, UserRound, Wand2, X, ArrowDown, ArrowUp, Trash2,
} from './icons';
import { api } from '../lib/api';
import { formatCostUsd, stageColor, stageLabel as usageStageLabel, summarizeUsage } from '../lib/usage';
import { APP_VERSION } from '../lib/version';
import { watchTheme } from '../lib/theme';
import type {
  DocumentSummary, GalleryGroup, Illustration, ImageFamily, ImagePreset, ModelProfile, PluginSourcePreview, Preset, PresetListEntry, Sheet,
  SheetExport, SheetListEntry, Sampling, StoryScriptSummary, TableData, UsageSummary, WritingSkill,
} from '../types';
import { describeColumn, summarizeEntry } from '../lib/sheets';
import { rowLight, sheetLightState, toggleRowLight, toggleSheetLight } from '../lib/sheetLights';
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
import { SheetRefillDialog } from './SheetRefillDialog';
import { Select } from './Select';
import { Chips } from './Chips';
import { Segmented } from './Segmented';
import { Stepper } from './Stepper';
import { SliderField } from './SliderField';
import { Switch } from './Switch';
import { MultiSelect } from './MultiSelect';
import { useConfirm } from './ConfirmDialog';
import { uia, UIA_IDS } from '../lib/uia';

interface Props {
  open: boolean;
  profiles: ModelProfile[];
  chatId: string | null;
  profileId: string;
  onProfileChange: (id: string) => void;
  onClose: () => void;
  onSavedProfile: (profile: ModelProfile) => void;
  onProfilesChanged: () => void;
  notify: (message: string) => void;
}

type Tab = 'models' | 'presets' | 'sheets' | 'illustration' | 'writing' | 'plugins' | 'user' | 'general' | 'usage' | 'gallery' | 'about';

/** 上下文长度常用档位（chips），下面仍保留数字输入做自定义。 */
const CONTEXT_CHIPS = [
  { value: '0', label: '不限' },
  { value: '8192', label: '8K' },
  { value: '16384', label: '16K' },
  { value: '32768', label: '32K' },
  { value: '65536', label: '64K' },
  { value: '128000', label: '128K' },
  { value: '200000', label: '200K' },
];
const tabs: { id: Tab; label: string; hint: string; icon: typeof KeyRound }[] = [
  { id: 'models', label: '模型', hint: '服务与凭据', icon: KeyRound },
  { id: 'presets', label: '预设', hint: '提示词顺序', icon: ScrollText },
  { id: 'sheets', label: '表格', hint: 'MVU · TavernDB', icon: Database },
  { id: 'illustration', label: '插图', hint: '图片服务与风格', icon: Palette },
  { id: 'writing', label: '写作', hint: '技能与文风', icon: Wand2 },
  { id: 'plugins', label: '插件', hint: '骰子 · JS 插件', icon: Plug },
  { id: 'user', label: '用户', hint: '玩家人设', icon: UserRound },
  { id: 'general', label: '通用', hint: '阅读 · 诊断', icon: Settings2 },
  { id: 'usage', label: '用量', hint: 'Token · 耗时 · 工具', icon: Activity },
  { id: 'gallery', label: '图库', hint: '生成图片', icon: GalleryVerticalEnd },
  { id: 'about', label: '关于', hint: '更新 · 全量备份', icon: Info },
];

const emptyProfile: ModelProfile = {
  id: '', name: '默认模型', kind: 'openai', endpoint: 'https://api.openai.com/v1',
  model: '', temperature: 0.8, maxTokens: 2048, updatedAt: 0,
  serviceId: '', serviceName: '', size: '1024x1024', style: '', voice: '',
  reasoning: null, contextSize: 0,
};
const endpoints: Record<string, string> = {
  openai: 'https://api.openai.com/v1',
  responses: 'https://api.openai.com/v1',
  claude: 'https://api.anthropic.com/v1',
  gemini: 'https://generativelanguage.googleapis.com/v1beta',
  embedding: 'https://api.openai.com/v1',
  rerank: 'https://api.openai.com/v1',
};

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

function newMedia(kind: 'image' | 'tts'): MediaService {
  const id = `${kind}-${Date.now().toString(36)}`;
  return kind === 'image'
    ? { id, name: '新图片服务', endpoint: 'https://image.novelai.net', model: 'nai-diffusion-4-5-full', size: '1024x1024', style: '' }
    : { id, name: '新语音服务', endpoint: 'https://api.openai.com/v1', model: 'gpt-4o-mini-tts', voice: 'alloy', vendor: 'openai' };
}

export function SettingsCenter({ open, profiles, chatId, profileId, onProfileChange, onClose, onSavedProfile, onProfilesChanged, notify }: Props) {
  const confirm = useConfirm();
  const [tab, setTab] = useState<Tab>('models');
  const [modelsKind, setModelsKind] = useState<'text' | 'image' | 'tts'>('text');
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

  const refreshSheets = useCallback(async () => {
    const next = await api.listSheets();
    setSheets(next);
    const active = next.find((item) => item.active) ?? next[0];
    if (active) {
      setSheetName(active.name);
      setSheetDetail(await api.sheetDetail(active.name));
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
  const togglePrompt = async (identifier: string, enabled: boolean) => {
    if (!preset) return;
    try { setPreset(await api.togglePresetItem(preset.name, identifier, enabled)); await refreshPresets(); }
    catch (reason) { setError(String(reason)); }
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
      const path = await pickFile({ multiple: false, filters: [{ name: 'TavernDB 表格模板', extensions: ['json'] }] });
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
      await refreshSheets();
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
  return <div className="settings-center" role="dialog" aria-modal="true" {...uia(UIA_IDS.settings.root, 'GoRP 设置中心')}>
    <aside className="settings-rail">
      <header><h1>设置中心</h1></header>
      <nav role="tablist" {...uia(UIA_IDS.settings.nav, '设置导航')}>{tabs.map(({ id, label, hint, icon: Icon }) => <button key={id} role="tab" aria-selected={tab === id} {...uia(`${UIA_IDS.settings.tabPrefix}${id}`, label)} className={tab === id ? 'active' : ''} onClick={() => setTab(id)}><Icon size={17} /><span><strong>{label}</strong><small>{hint}</small></span></button>)}</nav>
      <footer><span>数据保存在本机</span><button onClick={onClose}><X size={16} />关闭</button></footer>
    </aside>
    <main className="settings-main" {...uia(UIA_IDS.settings.main, '设置内容区')}>
      <header className="settings-title"><h2>{tabs.find((item) => item.id === tab)?.label}</h2><button className="icon-button" onClick={onClose} {...uia(UIA_IDS.settings.close, '关闭设置')}><X size={20} /></button></header>
      {error && <p className="error-banner">{error}<button onClick={() => setError('')}>×</button></p>}
      {tab === 'models' && <ModelsPanel initialKind={modelsKind} profiles={profiles} settings={settings} saveSetting={saveSetting} notify={notify} onProfilesChanged={onProfilesChanged} onSaved={(profile) => { onSavedProfile(profile); notify('模型配置已保存'); }} />}
      {tab === 'presets' && <PresetsPanel presets={presets} preset={preset} presetName={presetName} onImport={importPreset} onChoose={choosePreset} onToggle={togglePrompt} onMove={movePrompt} onSampling={saveSampling} onRaw={async (raw) => { const next = await api.savePresetRaw(presetName, raw); setPreset(next); notify('原始预设 JSON 已保存'); }} onDelete={async (name) => {
        const confirmed = await confirm({
          title: '删除预设',
          message: `删除预设「${name}」？`,
          confirmLabel: '确认删除',
          tone: 'danger',
        });
        if (!confirmed) return;
        try { await api.deletePreset(name); await refreshPresets(); notify('预设已删除'); } catch (reason) { setError(String(reason)); }
      }} />}
      {tab === 'sheets' && <SheetsPanel list={sheets} detail={sheetDetail} selected={sheetName} chatId={chatId} tableData={tableData}
        onImport={importSheets} onChoose={chooseSheets} onLight={saveSheetLight} onFrequency={saveSheetFrequency} onDelete={async (name) => {
          const confirmed = await confirm({
            title: '删除表格模板',
            message: `删除表格模板「${name}」？`,
            confirmLabel: '确认删除',
            tone: 'danger',
          });
          if (!confirmed) return;
          try { await api.deleteSheets(name); await refreshSheets(); notify('表格模板已删除'); } catch (reason) { setError(String(reason)); }
        }} onRefreshData={async () => { if (chatId) setTableData(await api.getTableData(chatId)); }} />}
      {tab === 'illustration' && <IllustrationPanel settings={settings} styles={styles} stylePresets={stylePresets} saveSetting={saveSetting} notify={notify}
        onOpenModels={() => { setModelsKind('image'); setTab('models'); }}
        onSaveStyle={async (name, data) => { try { await api.saveStyle(name, data); await refreshDocs(); notify('插图风格已保存'); } catch (reason) { setError(String(reason)); } }}
        onDeleteStyle={async (name) => { await api.deleteStyle(name); await refreshDocs(); }} />}
      {tab === 'writing' && <WritingPanel settings={settings} saveSetting={saveSetting} profileId={profileId} />}
      {tab === 'plugins' && <PluginsPanel settings={settings} saveSetting={saveSetting} plugins={plugins} profileId={profileId} notify={notify}
        onReload={refreshDocs}
        onSavePlugin={async (name, data) => { try { await api.savePlugin(name, data); await refreshDocs(); notify('插件配置已保存'); } catch (reason) { setError(String(reason)); throw reason; } }}
        onDeletePlugin={async (name) => { await api.deletePlugin(name); await refreshDocs(); }} />}
      {tab === 'user' && <UserPanel settings={settings} saveSetting={saveSetting} />}
      {tab === 'general' && <GeneralPanel settings={settings} saveSetting={saveSetting} profiles={profiles} profileId={profileId} onProfileChange={onProfileChange} onOpenModels={() => { setModelsKind('text'); setTab('models'); }} notify={notify} />}
      {tab === 'usage' && <UsagePanel notify={notify} />}
      {tab === 'gallery' && <GalleryPanel settings={settings} saveSetting={saveSetting} notify={notify} />}
      {tab === 'about' && <AboutPanel notify={notify} />}
    </main>
  </div>;
}

function ModelsPanel({ initialKind = 'text', profiles, settings, saveSetting, notify, onSaved, onProfilesChanged }: { initialKind?: 'text' | 'image' | 'tts'; profiles: ModelProfile[]; settings: Record<string, string>; saveSetting: (key: string, value: string | null) => Promise<void>; notify: (message: string) => void; onSaved: (profile: ModelProfile) => void; onProfilesChanged: () => void }) {
  const confirm = useConfirm();
  const [profile, setProfile] = useState<ModelProfile>(profiles[0] ?? emptyProfile);
  const [modelKind, setModelKind] = useState<'text' | 'image' | 'tts'>(initialKind);
  useEffect(() => { setModelKind(initialKind); }, [initialKind]);
  const [apiKey, setApiKey] = useState('');
  const [imageServices, setImageServices] = useState<MediaService[]>(() => parseMedia(settings.image_services));
  const [ttsServices, setTtsServices] = useState<MediaService[]>(() => parseMedia(settings.tts_services));
  const [serviceKeys, setServiceKeys] = useState<Record<string, string>>({});
  const [mediaKeyState, setMediaKeyState] = useState<Record<string, boolean>>({});
  const refreshMediaKey = useCallback(async (kind: 'image' | 'tts', id: string) => {
    if (!id) return;
    try { const present = await api.mediaKeyPresent(kind, id); setMediaKeyState((state) => ({ ...state, [`${kind}:${id}`]: present })); }
    catch { setMediaKeyState((state) => ({ ...state, [`${kind}:${id}`]: false })); }
  }, []);
  useEffect(() => { setImageServices(parseMedia(settings.image_services)); setTtsServices(parseMedia(settings.tts_services)); }, [settings.image_services, settings.tts_services]);
  useEffect(() => {
    for (const service of parseMedia(settings.image_services)) void refreshMediaKey('image', service.id);
    for (const service of parseMedia(settings.tts_services)) void refreshMediaKey('tts', service.id);
  }, [settings.image_services, settings.tts_services, refreshMediaKey]);
  const [creating, setCreating] = useState(false);
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [testResult, setTestResult] = useState('');
  const [showKey, setShowKey] = useState(false);
  const [availableModels, setAvailableModels] = useState<string[]>([]);
  const [fetchingModels, setFetchingModels] = useState(false);
  const [keyPath, setKeyPath] = useState('');
  const [keyPassword, setKeyPassword] = useState('');
  const [keyMessage, setKeyMessage] = useState('');
  const [importing, setImporting] = useState(false);
  const [keyPresent, setKeyPresent] = useState<boolean | null>(null);
  const refreshKeyState = useCallback(async (id: string) => {
    if (!id) { setKeyPresent(null); return; }
    try { setKeyPresent(await api.profileKeyPresent(id)); } catch { setKeyPresent(null); }
  }, []);
  useEffect(() => { void refreshKeyState(profile.id); }, [profile.id, refreshKeyState]);
  useEffect(() => { if (!creating && profiles.length && !profile.id) setProfile(profiles[0]); }, [profiles, creating, profile.id]);
  const update = <K extends keyof ModelProfile>(key: K, value: ModelProfile[K]) => setProfile((current) => ({ ...current, [key]: value }));
  const save = async () => {
    setSaving(true);
    try {
      const saved = await api.saveProfile(profile, apiKey || undefined);
      onSaved(saved);
      setCreating(false);
      if (apiKey) setKeyPresent(true); else void refreshKeyState(saved.id);
    } catch (reason) { setTestResult(`保存失败：${String(reason)}`); }
    finally { setSaving(false); }
  };
  const mediaServices = modelKind === 'image' ? imageServices : ttsServices;
  const setMediaServices = modelKind === 'image' ? setImageServices : setTtsServices;
  const updateMedia = (id: string, patch: Partial<MediaService>) => setMediaServices((items) => items.map((item) => item.id === id ? { ...item, ...patch } : item));
  const [testingMediaId, setTestingMediaId] = useState<string | null>(null);
  const [mediaTestNotice, setMediaTestNotice] = useState('');
  const testMedia = async (kind: 'image' | 'tts', service: MediaService) => {
    setTestingMediaId(service.id);
    setMediaTestNotice(`正在测试「${service.name || kind}」…`);
    try {
      await saveSetting(kind === 'image' ? 'image_services' : 'tts_services', JSON.stringify(kind === 'image' ? imageServices : ttsServices));
      const msg = await api.testMediaService(kind, service.id);
      setMediaTestNotice(msg);
      notify(msg);
    } catch (reason) {
      const err = `测试失败：${String(reason)}`;
      setMediaTestNotice(err);
      notify(err);
    } finally {
      setTestingMediaId(null);
    }
  };
  const serviceGroups = profiles.reduce<{ id: string; name: string; models: ModelProfile[] }[]>((groups, item) => {    const id = item.serviceId || item.id;
    let group = groups.find((entry) => entry.id === id);
    if (!group) { group = { id, name: item.serviceName || item.name, models: [] }; groups.push(group); }
    group.models.push(item);
    return groups;
  }, []);
  return <section className="settings-section models-section">
    <div className="settings-kind-tabs">
      <button className={modelKind === 'text' ? 'active' : ''} onClick={() => setModelKind('text')}>文本模型</button>
      <button className={modelKind === 'image' ? 'active' : ''} onClick={() => setModelKind('image')}>生图服务</button>
      <button className={modelKind === 'tts' ? 'active' : ''} onClick={() => setModelKind('tts')}>语音服务</button>
    </div>
    {modelKind === 'text' ? <div className="split">
    <nav className="settings-subnav"><button className={creating || !profile.id ? 'active' : ''} onClick={() => { setCreating(true); setProfile(emptyProfile); setApiKey(''); }}><Plus size={15} />新服务</button>
      {serviceGroups.map((group) => <div key={group.id} className="service-nav-group">
        <button className={!creating && (profile.serviceId || profile.id) === group.id ? 'active' : ''} onClick={() => { const first = group.models[0]; setCreating(false); setProfile(first); setApiKey(''); }}><KeyRound size={14} /><span>{group.name}</span><small>{group.models.length} 个模型</small></button>
        <div className="service-model-list">{group.models.map((item) => <button key={item.id} className={!creating && profile.id === item.id ? 'active' : ''} onClick={() => { setCreating(false); setProfile(item); setApiKey(''); }}><span>{item.name}</span><small>{item.model || item.kind}</small></button>)}</div>
      </div>)}
    </nav>
    <div className="models-pane">
    <div className="settings-form text-model-form">
      <div className="toolbar-row">{profile.id && <><button className="secondary" onClick={() => { const sid = profile.serviceId || profile.id; setCreating(true); setProfile({ ...emptyProfile, id: '', serviceId: sid, serviceName: profile.serviceName || profile.name, endpoint: profile.endpoint, kind: profile.kind }); setApiKey(''); }}><Plus size={15} />添加模型到本服务</button><button className="tiny danger" onClick={async () => { const confirmed = await confirm({ title: '删除模型', message: `删除模型「${profile.name}」？同服务下最后一个模型被删除时，服务 Key 也会清理。`, confirmLabel: '确认删除', tone: 'danger' }); if (!confirmed) return; try { await api.deleteProfile(profile.id); onProfilesChanged(); setCreating(true); setProfile(emptyProfile); setApiKey(''); notify('模型已删除'); } catch (reason) { notify(`删除失败：${String(reason)}`); } }}><Trash2 size={14} />删除模型</button></>}</div>
      <div className="form-grid two"><label>服务名称<input value={profile.serviceName ?? ''} onChange={(event) => update('serviceName', event.target.value)} placeholder="例如：基元律动" /></label><label>模型备注<input value={profile.name} onChange={(event) => update('name', event.target.value)} placeholder="例如：正文 / 填表" /></label></div>
      <div className="form-grid two"><label>协议<Select value={profile.kind} ariaLabel="协议" onChange={(val) => { update('kind', val); update('endpoint', endpoints[val]); }} options={[
        { value: 'openai', label: 'OpenAI 兼容' },
        { value: 'responses', label: 'OpenAI Responses' },
        { value: 'claude', label: 'Claude' },
        { value: 'gemini', label: 'Gemini' },
        { value: 'embedding', label: '向量（Embedding）' },
        { value: 'rerank', label: '重排（Rerank）' },
      ]} /></label><label>API 地址<input value={profile.endpoint} onChange={(event) => update('endpoint', event.target.value)} spellCheck={false} /></label></div>
      <div className="form-grid two">
        <label>模型<span className="model-fetch-row"><button type="button" className="tiny" disabled={fetchingModels || !profile.endpoint.trim()} onClick={async (event) => {
          event.preventDefault(); event.stopPropagation();
          setFetchingModels(true); setTestResult('正在获取模型列表…');
          try { const names = await api.listProfileModels(profile.id, profile.endpoint, profile.kind, apiKey || undefined); setAvailableModels(names); setTestResult(`已获取 ${names.length} 个模型`); }
          catch (reason) { setTestResult(`获取模型列表失败：${String(reason)}`); }
          finally { setFetchingModels(false); }
        }}>{fetchingModels ? <RefreshCw size={13} className="spin" /> : <RefreshCw size={13} />}获取模型列表</button></span><input list="profile-model-options" value={profile.model} onChange={(event) => update('model', event.target.value)} placeholder="例如 gpt-4o-mini / deepseek-v4.1" spellCheck={false} /></label>
        <label>服务 API Key<span className="model-fetch-row"><span className={`key-state ${keyPresent ? 'ok' : ''}`}>{keyPresent === null ? '' : keyPresent ? '已保存 Key' : '未配置 Key'}</span><button type="button" className="tiny" onClick={(event) => { event.preventDefault(); event.stopPropagation(); setShowKey((value) => !value); }}>{showKey ? '隐藏' : '显示'}</button></span><input type={showKey ? 'text' : 'password'} value={apiKey} onChange={(event) => setApiKey(event.target.value)} placeholder={profile.id ? '留空保留原密钥' : '写入系统凭据库'} autoComplete="off" /></label>
      </div>
      <datalist id="profile-model-options">{availableModels.map((name) => <option key={name} value={name} />)}</datalist>
      {profile.kind === 'embedding' || profile.kind === 'rerank' ? (
        <div className="form-grid two">
          <label>检索服务商<Select value={profile.style ?? ''} ariaLabel="检索服务商" onChange={(val) => update('style', val)} options={[
            { value: '', label: '自动识别' },
            { value: 'openai', label: 'OpenAI / 硅基 / Jina' },
            { value: 'gemini', label: 'Gemini' },
            { value: 'cohere', label: 'Cohere' },
            { value: 'voyage', label: 'Voyage' },
          ]} /></label>
          <p className="security-note" style={{ alignSelf: 'end' }}>用于向量召回 / 重排，点击「测试连接」可检验维度或排序结果。</p>
        </div>
      ) : <>
        <div className="form-grid two">
          <div className="choice-chips-field"><SliderField label="温度" min={0} max={2} step={0.1} value={profile.temperature} displayValue={profile.temperature.toFixed(1)} minLabel="严谨 0.0" maxLabel="发散 2.0" onChange={(value) => update('temperature', value)} /></div>
          <label>最大输出 Token<div className="choice-chips-field"><Chips ariaLabel="最大输出 Token" value={String(profile.maxTokens)} onChange={(val) => update('maxTokens', Number(val))} options={[
            { value: '2048', label: '2K' },
            { value: '4096', label: '4K' },
            { value: '8192', label: '8K' },
            { value: '16384', label: '16K' },
            { value: '32768', label: '32K' },
          ]} /><input type="number" min="1" max="200000" value={profile.maxTokens} onChange={(event) => update('maxTokens', Number(event.target.value))} /></div></label>
        </div>
        <div className="form-grid two">
          {/* 思考强度是有限枚举，按 Kotlin 的选型用 chips 而不是下拉。 */}
          <label>思考强度<div className="choice-chips-field"><Chips ariaLabel="思考强度" value={profile.reasoning ?? ''} onChange={(val) => update('reasoning', val || null)} options={[
            { value: '', label: '自动' },
            { value: 'minimal', label: '最低' },
            { value: 'low', label: '低' },
            { value: 'medium', label: '中' },
            { value: 'high', label: '高' },
            { value: 'max', label: '最高' },
          ]} /></div></label>
          <label>上下文长度（0 不限）<div className="choice-chips-field"><Chips ariaLabel="上下文长度" value={String(profile.contextSize ?? 0)} onChange={(value) => update('contextSize', Number(value))} options={CONTEXT_CHIPS} /><input type="number" min="0" max="2000000" step="1024" value={profile.contextSize ?? 0} onChange={(event) => update('contextSize', Math.max(0, Number(event.target.value) || 0))} /></div></label>
        </div>
        <p className="security-note">预设采样参数优先于模型默认参数。</p>
      </>}
      <div className="service-group">
        <h4>生图与语音服务</h4>
        {imageServices.map((service) => <div key={service.id} className="diagnostic-card service-card">
          <div className="toolbar-row"><strong>{service.name || '图片服务'}</strong><span className={`key-state ${mediaKeyState[`image:${service.id}`] ? 'ok' : ''}`}>{mediaKeyState[`image:${service.id}`] === undefined ? '' : mediaKeyState[`image:${service.id}`] ? '已保存 Key' : '未配置 Key'}</span><button className="tiny" onClick={() => setImageServices((items) => items.filter((item) => item.id !== service.id))}>删除</button></div>
          <div className="form-grid two"><label>名称<input value={service.name} onChange={(event) => setImageServices((items) => items.map((item) => item.id === service.id ? { ...item, name: event.target.value } : item))} /></label><label>模型<input value={service.model} onChange={(event) => setImageServices((items) => items.map((item) => item.id === service.id ? { ...item, model: event.target.value } : item))} placeholder="nai-diffusion-4-5-full" spellCheck={false} /></label></div>
          <div className="form-grid two"><label>地址<input value={service.endpoint} onChange={(event) => setImageServices((items) => items.map((item) => item.id === service.id ? { ...item, endpoint: event.target.value } : item))} placeholder="https://image.novelai.net" spellCheck={false} /></label><label>尺寸<div className="choice-chips-field"><Chips ariaLabel="图片尺寸" value={service.size ?? '1024x1024'} onChange={(size) => setImageServices((items) => items.map((item) => item.id === service.id ? { ...item, size } : item))} options={['832x1216', '1216x832', '1024x1024', '1024x1536', '1536x1024'].map((item) => ({ value: item, label: item }))} /></div></label></div>
          <div className="form-grid two"><label>风格提示<input value={service.style ?? ''} onChange={(event) => setImageServices((items) => items.map((item) => item.id === service.id ? { ...item, style: event.target.value } : item))} placeholder="可留空" /></label><label>API Key<input type="password" value={serviceKeys[service.id] ?? ''} onChange={(event) => setServiceKeys((keys) => ({ ...keys, [service.id]: event.target.value }))} placeholder="仅写入当前服务凭据项" autoComplete="off" /></label></div>
          <div className="key-import-row"><button className="secondary" disabled={!(serviceKeys[service.id] ?? '').trim()} onClick={async () => { try { await saveSetting('image_services', JSON.stringify(imageServices)); if (!settings.image_service_id && imageServices[0]) await saveSetting('image_service_id', imageServices[0].id); await api.saveImageServiceKey(service.id, (serviceKeys[service.id] ?? '').trim()); setServiceKeys((keys) => ({ ...keys, [service.id]: '' })); void refreshMediaKey('image', service.id); notify(`「${service.name}」的 Key 已保存`); } catch (reason) { notify(`保存失败：${String(reason)}`); } }}><KeyRound size={15} />保存该服务 Key</button><button className="secondary" disabled={testingMediaId === service.id} onClick={() => void testMedia('image', service)}><Activity size={14} />{testingMediaId === service.id ? '测试中…' : '测试连接'}</button><span className="muted">可在插图页选择该服务。</span></div>
        </div>)}
        <div className="key-import-row"><button className="secondary" onClick={() => setImageServices((items) => [...items, newMedia('image')])}><Plus size={15} />添加生图服务</button><button className="primary" onClick={async () => { await saveSetting('image_services', JSON.stringify(imageServices)); notify('生图服务列表已保存'); }}><Save size={15} />保存服务列表</button></div>
        {ttsServices.map((service) => <div key={service.id} className="diagnostic-card service-card">
          <div className="toolbar-row"><strong>{service.name || '语音服务'}</strong><span className={`key-state ${mediaKeyState[`tts:${service.id}`] ? 'ok' : ''}`}>{mediaKeyState[`tts:${service.id}`] === undefined ? '' : mediaKeyState[`tts:${service.id}`] ? '已保存 Key' : '未配置 Key'}</span><button className="tiny" onClick={() => setTtsServices((items) => items.filter((item) => item.id !== service.id))}>删除</button></div>
          <div className="form-grid two"><label>名称<input value={service.name} onChange={(event) => setTtsServices((items) => items.map((item) => item.id === service.id ? { ...item, name: event.target.value } : item))} /></label><label>模型<input value={service.model} onChange={(event) => setTtsServices((items) => items.map((item) => item.id === service.id ? { ...item, model: event.target.value } : item))} placeholder="gpt-4o-mini-tts" spellCheck={false} /></label></div>
          <div className="form-grid two"><label>地址<input value={service.endpoint} onChange={(event) => setTtsServices((items) => items.map((item) => item.id === service.id ? { ...item, endpoint: event.target.value } : item))} placeholder="https://api.openai.com/v1" spellCheck={false} /></label><label>厂商<Select value={service.vendor ?? 'openai'} ariaLabel="语音厂商" onChange={(vendor) => setTtsServices((items) => items.map((item) => item.id === service.id ? { ...item, vendor } : item))} options={[
            { value: 'openai', label: 'OpenAI 兼容 /audio/speech' },
            { value: 'gemini', label: 'Gemini' },
            { value: 'minimax', label: 'MiniMax' },
          ]} /></label></div>
          <div className="form-grid two"><label>音色<input value={service.voice ?? ''} onChange={(event) => setTtsServices((items) => items.map((item) => item.id === service.id ? { ...item, voice: event.target.value } : item))} placeholder="alloy / Kore / female-shaonv" /></label><span className="muted">用于角色回复朗读，独立保存凭据。</span></div>
          <div className="form-grid two"><label>API Key<input type="password" value={serviceKeys[service.id] ?? ''} onChange={(event) => setServiceKeys((keys) => ({ ...keys, [service.id]: event.target.value }))} placeholder="仅写入当前服务凭据项" autoComplete="off" /></label><div className="key-import-row"><button className="secondary" disabled={!(serviceKeys[service.id] ?? '').trim()} onClick={async () => { try { await saveSetting('tts_services', JSON.stringify(ttsServices)); if (!settings.tts_service_id && ttsServices[0]) await saveSetting('tts_service_id', ttsServices[0].id); await api.saveTtsServiceKey(service.id, (serviceKeys[service.id] ?? '').trim()); setServiceKeys((keys) => ({ ...keys, [service.id]: '' })); void refreshMediaKey('tts', service.id); notify(`「${service.name}」的语音 Key 已保存`); } catch (reason) { notify(`保存失败：${String(reason)}`); } }}><KeyRound size={15} />保存语音 Key</button><button className="secondary" disabled={testingMediaId === service.id} onClick={() => void testMedia('tts', service)}><Activity size={14} />{testingMediaId === service.id ? '测试中…' : '测试连接'}</button></div></div>
        </div>)}
        {mediaTestNotice && <p className="test-banner">{mediaTestNotice}</p>}
        <div className="key-import-row"><button className="secondary" onClick={() => setTtsServices((items) => [...items, newMedia('tts')])}><Plus size={15} />添加语音服务</button><button className="primary" onClick={async () => { await saveSetting('tts_services', JSON.stringify(ttsServices)); notify('语音服务列表已保存'); }}><Save size={15} />保存语音服务列表</button></div>
      </div>
      <div className="key-import">
        <div className="key-import-row">
          <button className="secondary" onClick={async () => {
            const picked = await pickFile({ multiple: false, filters: [{ name: 'GoRP Key 文件', extensions: ['enc'] }] });
            if (typeof picked === 'string') { setKeyPath(picked); setKeyMessage(''); }
          }}><KeyRound size={15} />导入 Android Key 文件</button>
          {' '}
          <span className="key-path">{keyPath ? keyPath.split(/[\\/]/).pop() : '选择 keys.enc；解密后写入系统凭据库'}</span>
        </div>
        {keyPath && <div className="key-import-row">
          <input type="password" value={keyPassword} onChange={(event) => setKeyPassword(event.target.value)} placeholder="导出 Key 文件时设置的密码" autoComplete="off" />
          <button className="primary" disabled={importing || !keyPassword} onClick={async () => {
            setImporting(true); setKeyMessage('正在解密…');
            try {
              const result = await api.importKeyFile(keyPath, keyPassword, profile.id || undefined);
              setKeyMessage(result.message);
              setKeyPassword('');
              if (result.appliedText) setApiKey('');
              void refreshKeyState(profile.id);
            } catch (reason) { setKeyMessage(`导入失败：${String(reason)}`); }
            finally { setImporting(false); }
          }}>{importing ? '解密中…' : '解密并写入'}</button>
        </div>}
        {keyMessage && <p className="key-import-note">{keyMessage}</p>}
      </div>
      {testResult && <p className="test-banner">{testResult}</p>}
      <footer className="section-actions"><button disabled={testing || !profile.id} onClick={async () => { setTesting(true); setTestResult('正在连接…'); try { const answer = await api.testProfile(profile.id); setTestResult(`连通成功，模型回复：${answer || '(空)'}`); } catch (reason) { setTestResult(`连接失败：${String(reason)}`); } finally { setTesting(false); } }}>{testing ? <RefreshCw size={14} className="spin" /> : <Activity size={15} />}测试连接</button><button className="primary" disabled={saving} onClick={() => void save()}><Save size={16} />{saving ? '保存中…' : '保存配置'}</button></footer>
    </div>
    </div>
    </div> : <div className="models-pane"><div className="settings-form media-kind-panel">
      <div className="media-service-list">
      {mediaServices.map((service) => {
        const svcApi = modelKind === 'image' ? (imageApiFromString(service.api) ?? imageApiOf(service)) : 'openai';
        const svcInfo = IMAGE_APIS.find((item) => item.id === svcApi) ?? IMAGE_APIS[0];
        const svcPresets = IMAGE_MODEL_PRESETS[svcApi] ?? [svcInfo.defaultModel];
        return <div key={service.id} className="diagnostic-card service-card">
        <div className="toolbar-row"><strong>{service.name || (modelKind === 'image' ? '生图服务' : '语音服务')}</strong><span className={`key-state ${mediaKeyState[`${modelKind}:${service.id}`] ? 'ok' : ''}`}>{mediaKeyState[`${modelKind}:${service.id}`] ? '已保存 Key' : '未配置 Key'}</span><button className="tiny" onClick={() => setMediaServices((items) => items.filter((item) => item.id !== service.id))}>删除</button></div>
        {modelKind === 'image' && <label>图片后端<Chips value={svcApi} ariaLabel="图片后端" onChange={(val) => {
          const nextApi = val as ImageApi;
          const nextInfo = IMAGE_APIS.find((item) => item.id === nextApi) ?? IMAGE_APIS[0];
          const isDefaultEndpoint = !service.endpoint.trim() || IMAGE_APIS.some((item) => item.defaultEndpoint === service.endpoint.trim());
          const isDefaultModel = !service.model.trim() || IMAGE_APIS.some((item) => item.defaultModel === service.model.trim()) || Object.values(IMAGE_MODEL_PRESETS).some((list) => list.includes(service.model.trim()));
          updateMedia(service.id, {
            api: nextApi,
            ...(isDefaultEndpoint ? { endpoint: nextInfo.defaultEndpoint } : {}),
            ...(isDefaultModel ? { model: nextInfo.defaultModel } : {}),
          });
        }} options={IMAGE_APIS.map((item) => ({ value: item.id, label: item.label }))} /></label>}
        <div className="form-grid two"><label>名称<input value={service.name} onChange={(event) => updateMedia(service.id, { name: event.target.value })} /></label><label>API 地址<input value={service.endpoint} onChange={(event) => updateMedia(service.id, { endpoint: event.target.value })} placeholder={modelKind === 'image' ? svcInfo.defaultEndpoint : 'https://api.openai.com/v1'} spellCheck={false} /></label></div>
        {modelKind === 'image'
          ? <label>生图模型<div className="choice-chips-field"><Chips value={service.model} ariaLabel="常用生图模型" onChange={(model) => updateMedia(service.id, { model })} options={svcPresets.map((item) => ({ value: item, label: item }))} /><input value={service.model} onChange={(event) => updateMedia(service.id, { model: event.target.value })} placeholder={svcInfo.defaultModel} spellCheck={false} /></div></label>
          : <div className="form-grid two"><label>模型<input value={service.model} onChange={(event) => updateMedia(service.id, { model: event.target.value })} placeholder="gpt-4o-mini-tts" spellCheck={false} /></label><label>音色<input value={service.voice ?? ''} onChange={(event) => updateMedia(service.id, { voice: event.target.value })} placeholder="alloy / Kore" /></label></div>}
        <div className="form-grid two"><label>API Key<input type="password" value={serviceKeys[service.id] ?? ''} onChange={(event) => setServiceKeys((keys) => ({ ...keys, [service.id]: event.target.value }))} autoComplete="off" /></label><div className="key-import-row"><button className="secondary" disabled={!(serviceKeys[service.id] ?? '').trim()} onClick={async () => {
          try {
            await saveSetting(modelKind === 'image' ? 'image_services' : 'tts_services', JSON.stringify(mediaServices));
            if (modelKind === 'image') await api.saveImageServiceKey(service.id, (serviceKeys[service.id] ?? '').trim());
            else await api.saveTtsServiceKey(service.id, (serviceKeys[service.id] ?? '').trim());
            setServiceKeys((keys) => ({ ...keys, [service.id]: '' }));
            void refreshMediaKey(modelKind, service.id);
            notify('服务与 Key 已保存');
          } catch (reason) { notify(`保存失败：${String(reason)}`); }
        }}><KeyRound size={15} />保存 Key</button><button className="secondary" disabled={testingMediaId === service.id} onClick={() => void testMedia(modelKind, service)}><Activity size={14} />{testingMediaId === service.id ? '测试中…' : '测试连接'}</button></div></div>
      </div>;
      })}
      </div>
      {mediaTestNotice && <p className="test-banner">{mediaTestNotice}</p>}
      <div className="key-import-row"><button className="secondary" onClick={() => setMediaServices((items) => [...items, newMedia(modelKind)])}><Plus size={15} />添加{modelKind === 'image' ? '生图' : '语音'}服务</button><button className="primary" onClick={async () => { await saveSetting(modelKind === 'image' ? 'image_services' : 'tts_services', JSON.stringify(mediaServices)); notify('服务列表已保存'); }}><Save size={16} />保存服务列表</button></div>
    </div></div>}
  </section>;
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
      <div className="preset-editor">{preset ? <>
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
      </> : <div className="empty-state"><ScrollText size={34} /><h3>选择一个预设</h3><p>选择预设以查看或设为当前</p></div>}</div>
    </div>
  </section>;
}

function SheetsPanel({ list, detail, selected, chatId, tableData, onImport, onChoose, onLight, onFrequency, onDelete, onRefreshData }: {
  list: SheetListEntry[]; detail: Sheet[]; selected: string; chatId: string | null;
  tableData: TableData; onImport: () => void; onChoose: (name: string, activate: boolean) => void;
  onLight: (sheet: Sheet, exportConfig: SheetExport) => Promise<void>;
  onFrequency: (sheet: Sheet, frequency: number) => Promise<void>;
  onDelete: (name: string) => void; onRefreshData: () => Promise<void>;
}) {
  const [refillSheet, setRefillSheet] = useState<Sheet | null>(null);
  const selectedActive = list.some((item) => item.name === selected && item.active);
  return <section className="settings-section sheets-workspace">
    <div className="toolbar-row"><button onClick={onImport}><Plus size={15} />导入表格模板</button>{chatId && <button onClick={() => void onRefreshData()}><RefreshCw size={15} />刷新当前对话数据</button>}</div>
    <div className="preset-layout">
      <aside className="preset-list">{list.length === 0 && <div className="empty-state"><Database size={30} /><p>导入表格模板后，生成会注入 DDL 与当前表数据，并解析 SQL 填表。</p></div>}
        {list.map((item) => <article key={item.name} className={item.name === selected ? 'active' : ''}><button className="preset-main" onClick={() => onChoose(item.name, true)}><span>{item.name}{item.active && <span className="pill">启用中</span>}</span><small>{summarizeEntry(item)}</small></button><div className="tiny-actions"><button onClick={() => onChoose(item.name, false)}>查看</button><button onClick={() => onDelete(item.name)}><Trash2 size={13} /></button></div></article>)}</aside>
      <div className="sheet-editor">{detail.length === 0 ? <div className="empty-state"><Database size={34} /><h3>暂无表格模板</h3><p>用于 MVU 状态、人物档案、物品与任务；DDL 需包含 row_id 列。</p></div> : <>
        {detail.map((sheet) => {
          const rows = chatId ? tableData[sheet.schema?.table ?? ''] ?? [] : [];
          const light = sheetLightState(sheet, rows);
          const freqValue = sheet.frequency && sheet.frequency > 0 ? sheet.frequency : '';
          return <article key={sheet.name} className="sheet-card">
          <header><div><h3>{sheet.name}</h3><p>{sheet.schema?.table} · {sheet.schema?.columns.length ?? 0} 列{sheet.schema?.maxRows ? ` · 最多 ${sheet.schema.maxRows} 行` : ''}{sheet.keyed ? ' · keyed' : ''}{sheet.periodic ? ' · periodic' : ''}{sheet.frequency && sheet.frequency > 0 ? ` · 每 ${sheet.frequency} 层` : ''}</p></div><div className="sheet-card-actions">{chatId && selectedActive && <button className="text-button" onClick={() => setRefillSheet(sheet)}><RefreshCw size={13} />重填此表</button>}<span className="pill">{sheet.schema?.label ?? sheet.name}</span></div></header>
          <div className="sheet-light-head">
            <StatusLight light={light.light} label={light.label} detail={light.detail}
              onClick={light.light === 'off' ? undefined : () => void onLight(sheet, toggleSheetLight(sheet))}
              title={light.light === 'off' ? '该表按 Kotlin 规则不进入世界书' : `点击切换为${light.light === 'blue' ? '绿灯·触发' : '蓝灯·常驻'}`} />
            <span className="muted small">{light.light === 'off' ? '不参与注入' : '点击状态灯切换'}</span>
            <label className="muted small" style={{ marginLeft: 'auto', display: 'inline-flex', alignItems: 'center', gap: 6 }}>
              更新频率（层）
              <input
                type="number"
                min="1"
                max="100"
                style={{ width: 84 }}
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
          </div>
          <details className="sql-details">
            <summary>查看建表结构（DDL）与字段说明</summary>
            <pre className="ddl-block">{sheet.ddl}</pre>
            {sheet.schema && sheet.schema.columns.length > 0 && <div className="sheet-column-list">{sheet.schema.columns.map((column) => <p key={column.name} className="muted">{describeColumn(column)}</p>)}</div>}
          </details>
          {sheet.note && <p className="muted">{sheet.note}</p>}
          {chatId && <TablePreview data={rows} sheet={sheet} onLight={(next) => void onLight(sheet, next)} />}
        </article>;
        })}
      </>}</div>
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
                  title={next ? `点击把第 ${index + 1} 行切换为${light === 'blue' ? '绿灯·触发' : '蓝灯·常驻'}` : '该表不进入世界书'}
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

const IMAGE_MODEL_PRESETS: Record<ImageApi, string[]> = {
  openai: ['gpt-image-1', 'dall-e-3'],
  novelai: ['nai-diffusion-4-5-full', 'nai-diffusion-4-5-curated', 'nai-diffusion-4-full', 'nai-diffusion-3'],
  gemini: ['gemini-2.5-flash-image', 'imagen-3.0-generate-002'],
  sd_webui: ['sd_xl_base_1.0'],
  comfyui: ['sd_xl_base_1.0.safetensors'],
};

function IllustrationPanel({ settings, styles, stylePresets, saveSetting, notify, onOpenModels, onSaveStyle, onDeleteStyle }: {
  settings: Record<string, string>; styles: DocumentSummary[]; stylePresets: ImagePreset[];
  saveSetting: (key: string, value: string | null) => Promise<void>;
  notify: (message: string) => void;
  onOpenModels: () => void;
  onSaveStyle: (name: string, data: unknown) => Promise<void>;
  onDeleteStyle: (name: string) => Promise<void>;
}) {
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
  const info = IMAGE_APIS.find((item) => item.id === backend) ?? IMAGE_APIS[0];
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
  const [styleSize, setStyleSize] = useState(settings.illustration_size ?? '1024x1024');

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
    if (settings.illustration_size) setStyleSize((current) => current === settings.illustration_size ? current : settings.illustration_size ?? current);
  }, [settings.illustration_prompt, settings.illustration_negative, settings.active_style, settings.illustration_size, stylePresets]);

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
    setStyleSize(preset.size ?? settings.illustration_size ?? '1024x1024');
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
    await onSaveStyle(name, { prompt: positive, positive, negative: styleNegative, size: styleSize, family: styleFamily });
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
          size: styleSize,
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

  return <section className="settings-section two-column illustration-section">
    <div className="settings-form">
      <div className="unified-route-bar">
        <span>
          <strong>生图后端、模型与 API Key</strong>
          <small>当前：{info.label} · {slot.model || info.defaultModel}（统一在「模型 → 生图服务」配置）</small>
        </span>
        <button type="button" className="secondary" onClick={onOpenModels}><KeyRound size={14} />前往生图服务 →</button>
      </div>
      <h3>生图服务与采样参数</h3>
      {services.length > 0
        ? <label>生图服务<Select value={activeServiceId} ariaLabel="生图服务" onChange={(id) => void selectService(id)} options={services.map((service) => {
          const svcApi = imageApiFromString(service.api) ?? imageApiOf(service);
          const svcInfo = IMAGE_APIS.find((item) => item.id === svcApi) ?? IMAGE_APIS[0];
          return { value: service.id, label: `${service.name || svcInfo.label} · ${service.model || svcInfo.defaultModel}` };
        })} /></label>
        : <p className="muted">尚未配置生图服务，请点击上方「前往生图服务 →」添加后端、模型与密钥。</p>}
      <label>尺寸<Chips value={slot.size} ariaLabel="图片尺寸" onChange={(size) => void updateSlot({ size })} options={[
        ...(!sizeOptions.includes(slot.size) && slot.size ? [{ value: slot.size, label: slot.size }] : []),
        ...sizeOptions.map((item) => ({ value: item, label: item })),
      ]} /></label>
      {params.style && <label>风格<input value={slot.style ?? ''} onChange={(event) => void updateSlot({ style: event.target.value })} placeholder="留空或 vivid / natural" /></label>}
      {params.workflow && <label>工作流<textarea rows={3} value={slot.workflow ?? ''} onChange={(event) => void updateSlot({ workflow: event.target.value })} placeholder="留空则使用内置文生图工作流。占位符：%prompt% %negative% %width% %height% %seed% %model%" /></label>}
      {params.sampling && <div className="form-grid three">
        <label>采样步数<Chips value={String(slot.steps ?? 28)} ariaLabel="采样步数" onChange={(val) => void updateSlot({ steps: Number(val) })} options={['20', '28', '30', '40'].map((item) => ({ value: item, label: item }))} /></label>
        <label>CFG<Chips value={String(slot.cfg ?? 7)} ariaLabel="CFG" onChange={(val) => void updateSlot({ cfg: Number(val) })} options={['6', '7', '7.5', '9'].map((item) => ({ value: item, label: item }))} /></label>
        <label>采样器<Chips value={slot.sampler ?? 'euler_ancestral'} ariaLabel="采样器" onChange={(sampler) => void updateSlot({ sampler })} options={['euler_ancestral', 'euler', 'dpmpp_2m', 'dpmpp_sde', 'DDIM'].map((item) => ({ value: item, label: item }))} /></label>
      </div>}
      <label className="switch-row"><span><strong>启用插图</strong><small>生成角色回复后按关键词建议插图</small></span><Switch label="启用插图" checked={settings.illustration_enabled === 'true'} onChange={(checked) => void saveSetting('illustration_enabled', checked ? 'true' : 'false')} /></label>
      <div className="form-grid two">
        <label>正面提示词<textarea rows={2} value={styleFront} onChange={(event) => { const value = event.target.value; setStyleFront(value); void persistWorking(value, styleBack, styleNegative); }} placeholder={promptParams.naturalLanguage ? '用完整句子描述角色、姿态、场景与光线' : 'masterpiece, best quality, illustration'} /></label>
        <label>反面提示词<textarea rows={2} value={styleBack} onChange={(event) => { const value = event.target.value; setStyleBack(value); void persistWorking(styleFront, value, styleNegative); }} placeholder="detailed background, cinematic lighting, depth of field" /></label>
      </div>
      <label>负面提示词<textarea rows={2} value={styleNegative} onChange={(event) => { const value = event.target.value; setStyleNegative(value); void persistWorking(styleFront, styleBack, value); }} placeholder="lowres, bad anatomy, bad hands, text, watermark" /></label>
    </div>
    <div className="settings-form">
      <h3>风格预设</h3>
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
      <label>选择风格预设<Select
        value={activePreset ?? ''}
        ariaLabel="风格预设"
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
      <label>尺寸<Chips value={styleSize} ariaLabel="风格尺寸" onChange={setStyleSize} options={['832x1216', '1216x832', '1024x1024', '1024x1536', '1536x1024'].map((item) => ({ value: item, label: item }))} /></label>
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
  </section>;
}

const stageLabels: Record<string, string> = { write: '正文', review: '评审', plan: '构思', update: '填表', image: '插图' };
const stageOrder = ['write', 'review', 'plan', 'update', 'image'];

function WritingPanel({ settings, saveSetting, profileId }: { settings: Record<string, string>; saveSetting: (key: string, value: string | null) => Promise<void>; profileId: string }) {
  const confirm = useConfirm();
  const [catalog, setCatalog] = useState<WritingSkill[]>([]);
  const [enabled, setEnabled] = useState<string[]>([]);
  const [scripts, setScripts] = useState<StoryScriptSummary[]>([]);
  const [stage, setStage] = useState('write');
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [body, setBody] = useState('');
  const [showDistill, setShowDistill] = useState(false);
  const [sampleText, setSampleText] = useState('');
  const [distillRequest, setDistillRequest] = useState('');
  const [distilling, setDistilling] = useState(false);
  const [distillError, setDistillError] = useState('');
  const [importingScript, setImportingScript] = useState(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');
  const load = useCallback(async () => {
    try {
      const value = await api.listWritingSkills();
      setCatalog(value.catalog);
      setEnabled(value.enabled);
    } catch (reason) { setMessage(`读取 Skill 失败：${String(reason)}`); }
    if (typeof api.listStoryScripts === 'function') {
      try {
        setScripts(await api.listStoryScripts());
      } catch {
        setScripts([]);
      }
    }
  }, []);
  useEffect(() => { void load(); }, [load]);
  const importScript = async () => {
    if (typeof api.importStoryScriptFile !== 'function') return;
    try {
      const selected = await pickFile({
        multiple: false,
        filters: [{ name: '剧本 / 小说文本', extensions: ['txt', 'md', 'markdown', 'epub'] }],
      });
      const path = Array.isArray(selected) ? selected[0] : selected;
      if (!path) return;
      setImportingScript(true);
      setMessage('');
      const created = await api.importStoryScriptFile(path);
      setScripts(await api.listStoryScripts());
      setMessage(`已导入剧本「${created.name}」（${created.chars} 字）`);
    } catch (reason) {
      setMessage(`导入剧本失败：${String(reason)}`);
    } finally {
      setImportingScript(false);
    }
  };
  const removeScript = async (scriptName: string) => {
    if (typeof api.deleteStoryScript !== 'function') return;
    const confirmed = await confirm({
      title: '删除剧本',
      message: `删除剧本「${scriptName}」？绑定它的卡会变回自由游玩。`,
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    try {
      await api.deleteStoryScript(scriptName);
      setScripts(await api.listStoryScripts());
      setMessage(`已删除剧本「${scriptName}」`);
    } catch (reason) {
      setMessage(`删除剧本失败：${String(reason)}`);
    }
  };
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
      <div className="toolbar-row" style={{ justifyContent: 'space-between', marginTop: 12 }}>
        <h3>剧本库</h3>
        <button type="button" className="secondary" disabled={importingScript} onClick={() => void importScript()}>
          <Plus size={14} />{importingScript ? '导入中…' : '导入剧本（TXT / Markdown / EPUB）'}
        </button>
      </div>
      {scripts.length === 0 ? (
        <p className="muted">暂无独立剧本。可在卡片设置里为任意角色卡绑定剧本并按楼推进。</p>
      ) : (
        <div className="script-library-list">
          {scripts.map((item) => (
            <div key={item.name} className="script-library-row">
              <span><strong>{item.name}</strong><small>{item.chars} 字</small></span>
              <button type="button" className="icon-button danger" aria-label={`删除剧本 ${item.name}`} onClick={() => void removeScript(item.name)}>
                <Trash2 size={14} />
              </button>
            </div>
          ))}
        </div>
      )}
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
        const doc = JSON.parse(raw) as { enabled?: boolean };
        setEnabledMap((current) => ({ ...current, [item.id]: typeof doc.enabled === 'boolean' ? doc.enabled : null }));
      } catch {
        setEnabledMap((current) => ({ ...current, [item.id]: null }));
      }
    }
  }, [plugins]);

  useEffect(() => { void hydrate(); }, [hydrate]);

  const header = source.match(/^[\s]*\/\*@gorp\s*([\s\S]*?)\*\//);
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
      const maybe = updated as DocumentSummary & { enabled?: boolean };
      setEnabledMap((current) => ({ ...current, [item.id]: typeof maybe.enabled === 'boolean' ? maybe.enabled : next }));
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
    const ok = await confirm({
      title: `${existing ? '更新' : '安装'}插件「${preview.name}」v${preview.version}`,
      message: `${preview.description || '无描述'}\n\n声明权限：${permText}${hostText}${toolText}`,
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
    const picked = await pickFile({ multiple: false, filters: [{ name: 'GoRP 插件脚本', extensions: ['js'] }] });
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
  return <section className="settings-section two-column plugins-section">
    <div className="settings-form">
      <h3>内置插件</h3>
      <label className="switch-row"><span><strong>剧本</strong><small>按进度注入剧本片段</small></span><Switch label="剧本" checked={settings.plugin_script !== 'false'} onChange={(checked) => void saveSetting('plugin_script', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><span><strong>插图</strong><small>按分镜或出图块生成插图</small></span><Switch label="插图" checked={settings.illustration_enabled === 'true'} onChange={(checked) => void saveSetting('illustration_enabled', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><span><strong>骰子工具</strong><small>允许模型调用 roll_dice</small></span><Switch label="骰子工具" checked={settings.plugin_dice === 'true'} onChange={(checked) => void saveSetting('plugin_dice', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><span><strong>记录表工具</strong><small>允许模型查询与填写 TavernDB 表</small></span><Switch label="记录表工具" checked={settings.plugin_sheets === 'true'} onChange={(checked) => void saveSetting('plugin_sheets', checked ? 'true' : 'false')} /></label>
    </div>
    <div className="settings-form">
      <h3>插件列表</h3>
      <div className="doc-list plugin-list">{plugins.map((item) => {
        const state = enabledMap[item.id];
        return <Fragment key={item.id}>
          <article className={name === item.id ? 'active' : ''}>
            <div className="plugin-row-main">
              <Switch
                className="prompt-switch"
                label={`启用 ${item.name}`}
                checked={state === true}
                onChange={(checked) => void toggleEnabled(item, checked)}
              />
              <span className="plugin-row-copy">
                <button type="button" className="link" onClick={() => void load(item.id)}>{item.name}</button>
                <small>{(isBuiltinPluginId(item.id) ? '内置' : '自定义') + ' · '}{state == null ? '未知' : state ? '已启用' : '已禁用'}</small>
              </span>
            </div>
            <button type="button" aria-label={`删除 ${item.name}`} onClick={() => void onDeletePlugin(item.id)}><Trash2 size={13} /></button>
          </article>
          {item.id === WEB_SEARCH_PLUGIN_ID && <WebSearchPluginConfig enabled={state} notify={notify} />}
        </Fragment>;
      })}</div>
      <div className="plugin-import-box">
        <div className="button-row">
          <button type="button" className="secondary" disabled={importing} onClick={() => void importPluginFromFile()}>从本地 .js 导入</button>
          <input value={importUrl} onChange={(event) => setImportUrl(event.target.value)} placeholder="https://…/plugin.js" spellCheck={false} />
          <button type="button" className="secondary" disabled={importing || !importUrl.trim()} onClick={() => void importPluginFromUrl()}>{importing ? '下载中…' : '从网址安装'}</button>
        </div>
      </div>
      <label>插件名<input value={name} onChange={(event) => setName(event.target.value)} placeholder="默认取清单 id" /></label>
      <label>插件源码<textarea className="code-input" rows={7} value={source} onChange={(event) => setSource(event.target.value)} spellCheck={false} /></label>
      <p className="muted">清单：{manifest.name || '未识别'} · id={manifest.id || '缺失'} · 权限={manifest.permissions?.join('、') || '无'} · 钩子={manifest.hooks?.join('、') || '无'}</p>
      <div className="button-row"><button className="primary" onClick={() => void save()}><Save size={15} />保存插件</button><button className="secondary" onClick={() => void run()}><Activity size={15} />运行一次</button></div>
      {result && <pre className="code-output">{result}</pre>}
    </div>
  </section>;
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

function UserPanel({ settings, saveSetting }: { settings: Record<string, string>; saveSetting: (key: string, value: string | null) => Promise<void> }) {
  const [name, setName] = useState(settings.user_name ?? '你');
  const [persona, setPersona] = useState(settings.persona ?? '');
  useEffect(() => { setName(settings.user_name ?? '你'); setPersona(settings.persona ?? ''); }, [settings.user_name, settings.persona]);
  return <section className="settings-section two-column">
    <div className="settings-form">
      <h3>玩家身份</h3>
      <label>显示名称<input value={name} onChange={(event) => setName(event.target.value)} /></label>
      <button className="primary" onClick={() => void saveSetting('user_name', name || '你')}><Save size={15} />保存名称</button>
    </div>
    <div className="settings-form">
      <h3>玩家人设</h3>
      <label>Persona<textarea rows={12} value={persona} onChange={(event) => setPersona(event.target.value)} placeholder="外貌、身份、能力、说话方式" /></label>
      <button className="primary" onClick={() => void saveSetting('persona', persona || null)}><Save size={15} />保存人设</button>
    </div>
  </section>;
}

function GeneralPanel({ settings, saveSetting, profiles, profileId, onProfileChange, onOpenModels, notify }: {
  settings: Record<string, string>; saveSetting: (key: string, value: string | null) => Promise<void>;
  profiles: ModelProfile[]; profileId: string; onProfileChange: (id: string) => void; onOpenModels: () => void; notify: (message: string) => void;
}) {
  const imageServices = parseMedia(settings.image_services);
  const ttsServices = parseMedia(settings.tts_services);
  return <section className="settings-section two-column">
    <div className="settings-form">
      <div className="unified-route-bar">
        <span><strong>默认模型</strong><small>修改 API 地址与密钥统一前往「模型与服务」</small></span>
        <button type="button" className="secondary" onClick={onOpenModels}><KeyRound size={14} />管理模型与 Key →</button>
      </div>
      <label>默认对话模型<Select value={profileId} ariaLabel="默认对话模型" onChange={(next) => { onProfileChange(next); void saveSetting('default_profile_id', next || null); }} options={[
        { value: '', label: '未配置' },
        ...profiles.map((item) => ({ value: item.id, label: `${item.serviceName ? `${item.serviceName} · ` : ''}${item.model || item.name}` })),
      ]} /></label>
      {imageServices.length > 0 && <label>默认生图服务<Select value={settings.image_service_id ?? imageServices[0]?.id ?? ''} ariaLabel="默认生图服务" onChange={(next) => void saveSetting('image_service_id', next || null)} options={imageServices.map((service) => ({ value: service.id, label: `${service.name} · ${service.model}` }))} /></label>}
      {ttsServices.length > 0 && <label>默认语音服务<Select value={settings.tts_service_id ?? ttsServices[0]?.id ?? ''} ariaLabel="默认语音服务" onChange={(next) => void saveSetting('tts_service_id', next || null)} options={ttsServices.map((service) => ({ value: service.id, label: `${service.name} · ${service.model}` }))} /></label>}
      <h3>阅读习惯</h3>
      <label>主题<Segmented value={settings.theme ?? 'light'} ariaLabel="主题" onChange={(val) => { const mode = val as 'dark' | 'light' | 'system'; watchTheme(mode); void saveSetting('theme', mode); }} options={[
        { value: 'light', label: '纸韵浅色' },
        { value: 'dark', label: '松墨深色' },
        { value: 'system', label: '跟随系统' },
      ]} /></label>
      <div className="form-grid two">
        <label>正文字号<Stepper min={12} max={24} step={1} unit="px" ariaLabel="正文字号" value={Number(settings.reading_font_size ?? 16) || 16} onChange={(val) => void saveSetting('reading_font_size', String(val))} /></label>
        <label>行高<Chips ariaLabel="行高" value={settings.reading_line_height ?? '1.7'} onChange={(val) => void saveSetting('reading_line_height', val)} options={[
          { value: '1.5', label: '紧凑 1.5' },
          { value: '1.7', label: '标准 1.7' },
          { value: '1.95', label: '宽松 1.95' },
        ]} /></label>
      </div>
      <label className="switch-row"><span><strong>宋体 / 衬线字体</strong><small>长篇连续阅读比无衬线更省眼</small></span><Switch label="宋体 / 衬线字体" checked={settings.reading_serif === 'true'} onChange={(checked) => void saveSetting('reading_serif', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><span><strong>流式输出</strong><small>关闭后等待完整回复一次性返回</small></span><Switch label="流式输出" checked={settings.streaming !== 'false'} onChange={(checked) => void saveSetting('streaming', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><span><strong>发送时自动滚动到底部</strong><small>浏览历史楼层时保持当前位置</small></span><Switch label="发送时自动滚动到底部" checked={settings.auto_scroll !== 'false'} onChange={(checked) => void saveSetting('auto_scroll', checked ? 'true' : 'false')} /></label>
    </div>
    <div className="settings-form">
      <h3>状态与记忆</h3>
      <label className="switch-row"><span><strong>MVU 变量</strong><small>解析回复里的 JSONPatch 并保存到楼层</small></span><Switch label="MVU 变量" checked={settings.mvu_enabled !== 'false'} onChange={(checked) => void saveSetting('mvu_enabled', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><span><strong>长期记忆</strong><small>将记忆纪要注入后续请求</small></span><Switch label="长期记忆" checked={settings.memory_enabled !== 'false'} onChange={(checked) => void saveSetting('memory_enabled', checked ? 'true' : 'false')} /></label>
      <label className="switch-row"><span><strong>记录表</strong><small>注入当前表数据与 DDL</small></span><Switch label="记录表" checked={settings.table_enabled !== 'false'} onChange={(checked) => void saveSetting('table_enabled', checked ? 'true' : 'false')} /></label>
      <div className="diagnostic-card"><h4>运行检查</h4><p>核心：Rust / SQLite WAL / 系统凭据库</p><button type="button" className="secondary" onClick={() => void api.dataDirectory().then((path) => notify(`数据目录：${path}`)).catch((reason) => notify(String(reason)))}><RefreshCw size={14} />查看数据目录</button></div>
    </div>
  </section>;
}

function AboutPanel({ notify }: { notify: (message: string) => void }) {
  const confirm = useConfirm();
  // 兜底值来自 tauri.conf.json（构建时注入），Tauri 窗口里再被 getVersion() 覆盖成安装包实际版本。
  const [version, setVersion] = useState(APP_VERSION);
  const [latest, setLatest] = useState('');
  const [checking, setChecking] = useState(false);
  const [message, setMessage] = useState('');
  const [backupPassword, setBackupPassword] = useState('');
  useEffect(() => { void getVersion().then(setVersion).catch(() => {}); }, []);
  const exportBackup = async () => {
    const path = await saveDialog({ defaultPath: `GoRP-${new Date().toISOString().slice(0, 10)}.zip`, filters: [{ name: 'GoRP 全量备份（Windows / Android 通用）', extensions: ['zip'] }] });
    if (!path) return;
    if (backupPassword.length < 6) { notify('备份密码至少 6 位'); return; }
    try { const bytes = await api.exportBackup(path, backupPassword); notify(`全量备份已导出（${(bytes / 1024).toFixed(1)} KB），包含角色卡、对话、插图、API 配置与 Key`); }
    catch (reason) { notify(`备份失败：${String(reason)}`); }
  };
  const restoreBackup = async () => {
    const path = await pickFile({ multiple: false, filters: [{ name: 'GoRP 全量备份（Windows / Android 通用）', extensions: ['zip', 'gorpbackup'] }] });
    if (!path) return;
    const confirmed = await confirm({
      title: '恢复全量备份',
      message: '恢复全量备份将覆盖当前角色卡、对话、插图、预设、表格、记忆、API 配置与凭据。支持恢复 Windows / Android 导出的 .zip 备份包，建议先导出当前备份。是否继续？',
      confirmLabel: '确认恢复',
      tone: 'danger',
    });
    if (!confirmed) return;
    try { await api.restoreBackup(path, backupPassword || undefined); notify('恢复完成（旧数据已备份至 rollback 目录），正在重新载入…'); setTimeout(() => window.location.reload(), 900); }
    catch (reason) { notify(`恢复失败：${String(reason)}`); }
  };
  const checkUpdate = async () => {
    setChecking(true); setMessage('');
    try {
      const response = await fetch('https://api.github.com/repos/JeremyWangCY/GoRP/releases/latest', { headers: { Accept: 'application/vnd.github+json' } });
      if (!response.ok) throw new Error(`GitHub 返回 ${response.status}`);
      const release = await response.json() as { tag_name?: string; html_url?: string; name?: string };
      const tag = (release.tag_name || release.name || '').replace(/^v/i, '');
      setLatest(tag);
      setMessage(tag && tag !== version ? `发现新版本 ${tag}，可打开发布页下载。` : `已是最新版本（${version}）。`);
    } catch (reason) { setMessage(`检查更新失败：${String(reason)}。可手动打开 GitHub 发布页。`); }
    finally { setChecking(false); }
  };
  return <section className="settings-section two-column about-section">
    <div className="settings-form">
      <div className="about-hero"><h2>GoRP</h2><p className="about-version">版本 {version}{latest ? ` · 远端 ${latest}` : ''}</p></div>
      <div className="diagnostic-card"><h4>更新检查</h4><div className="backup-actions"><button onClick={() => void checkUpdate()} disabled={checking}>{checking ? <RefreshCw size={14} className="spin" /> : <RefreshCw size={14} />}{checking ? '检查中…' : '检查更新'}</button><button onClick={() => void window.open('https://github.com/JeremyWangCY/GoRP/releases', '_blank')}>打开发布页</button></div>{message && <p className="key-import-note">{message}</p>}</div>
      <div className="diagnostic-card"><h4>备份与恢复</h4><div className="backup-actions"><button onClick={() => void exportBackup()}><Save size={14} />导出全量备份</button><button onClick={() => void restoreBackup()}><RefreshCw size={14} />导入并恢复（全量/分项）</button></div><label>备份密码<input type="password" value={backupPassword} onChange={(event) => setBackupPassword(event.target.value)} placeholder="至少 6 位" autoComplete="off" /></label></div>
      <div className="diagnostic-card"><h4>运行信息</h4><p>核心：Rust / SQLite WAL / 系统凭据库</p><button onClick={() => void api.dataDirectory().then((path) => notify(`数据目录：${path}`)).catch((reason) => notify(String(reason)))}><RefreshCw size={14} />查看数据目录</button></div>
    </div>
    <ExportPanel notify={notify} />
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
    {!summary || summary.rounds.length === 0 || !stats ? <div className="empty-state"><Activity size={34} /><h3>暂无用量记录</h3><p>暂无模型调用记录</p></div> : <>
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
