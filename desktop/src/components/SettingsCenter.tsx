import { useCallback, useEffect, useRef, useState } from 'react';
import { open as pickFile } from '@tauri-apps/plugin-dialog';
import {
  Activity, ChevronLeft, ChevronRight, Database, Info, KeyRound, Palette, Plug,
  Save, ScrollText, Settings2, Terminal, UserRound, Wand2, X,
} from './icons';
import { useMobile } from '../lib/useMobile';
import { useBackHandler, useEscapeKey } from '../lib/backStack';
import { api } from '../lib/api';
import type {
  DocumentSummary, ImagePreset, ModelProfile, Preset, PresetListEntry,
  Sampling, Sheet, SheetExport, SheetListEntry, TableData,
} from '../types';
import { sheetLightState } from '../lib/sheetLights';
import { LogsPanel } from './LogsPanel';
import { ModelsPanel } from './ModelsPanel';
import { PersonaPanel } from './PersonaPanel';
import { useConfirm } from './ConfirmDialog';
import { uia, UIA_IDS } from '../lib/uia';
import { PresetsPanel } from './settings/PresetsPanel';
import { SheetsPanel } from './settings/SheetsPanel';
import { IllustrationPanel } from './settings/IllustrationPanel';
import { WritingPanel } from './settings/WritingPanel';
import { PluginsPanel } from './settings/PluginsPanel';
import { GeneralPanel } from './settings/GeneralPanel';
import { AboutPanel } from './settings/AboutPanel';
import { BackupPanel } from './settings/BackupPanel';
import { UsagePanel } from './settings/UsagePanel';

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

type Tab = 'models' | 'presets' | 'sheets' | 'illustration' | 'writing' | 'plugins' | 'user' | 'general' | 'backup' | 'usage' | 'about' | 'logs';

const tabs: { id: Tab; label: string; icon: typeof KeyRound }[] = [
  { id: 'models', label: '模型', icon: KeyRound },
  { id: 'presets', label: '预设', icon: ScrollText },
  { id: 'sheets', label: '表格', icon: Database },
  { id: 'illustration', label: '插图', icon: Palette },
  { id: 'writing', label: '写作', icon: Wand2 },
  { id: 'plugins', label: '插件', icon: Plug },
  { id: 'user', label: '人设', icon: UserRound },
  { id: 'general', label: '通用', icon: Settings2 },
  { id: 'backup', label: '备份与导出', icon: Save },
  { id: 'usage', label: '用量', icon: Activity },
  { id: 'about', label: '关于', icon: Info },
  { id: 'logs', label: '日志', icon: Terminal },
];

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
  const closeOrPopPage = useCallback(() => {
    if (isMobile && mobilePage !== null) {
      setMobilePage(null);
    } else {
      onClose();
    }
  }, [isMobile, mobilePage, onClose]);
  useBackHandler(open, closeOrPopPage);
  useEscapeKey(open, closeOrPopPage);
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
    setStyles(nextStyles);
    setPlugins(nextPlugins);
    setStylePresets(nextStylePresets);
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
    window.dispatchEvent(new CustomEvent('parink:setting-changed', { detail: { key, value } }));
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
    } catch (reason) {
      setError(String(reason));
    }
  };
  const choosePreset = async (name: string, activate: boolean) => {
    try {
      if (activate) await api.selectPreset(name);
      setPresetName(name);
      setPreset(await api.presetDetail(name));
      await refreshPresets();
    } catch (reason) {
      setError(String(reason));
    }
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
    } catch (reason) {
      setError(String(reason));
    }
  };
  const chooseSheets = async (name: string, activate: boolean) => {
    try {
      if (activate) await api.selectSheets(name);
      setSheetName(name);
      setSheetDetail(await api.sheetDetail(name));
      await refreshSheets(name);
    } catch (reason) {
      setError(String(reason));
    }
  };
  const saveSheetLight = async (sheet: Sheet, exportConfig: SheetExport) => {
    if (!sheetName) return;
    try {
      setSheetDetail(await api.updateSheetExport(sheetName, sheet.name, exportConfig));
      notify(`「${sheet.name}」已切换为${sheetLightState({ ...sheet, export: exportConfig }).label}，已写入数据库`);
    } catch (reason) {
      setError(String(reason));
    }
  };
  const saveSheetFrequency = async (sheet: Sheet, frequency: number) => {
    if (!sheetName) return;
    try {
      setSheetDetail(await api.updateSheetFrequency(sheetName, sheet.name, frequency));
      notify(frequency > 1 ? `「${sheet.name}」已设为每 ${frequency} 层更新` : `「${sheet.name}」已设为每层更新`);
    } catch (reason) {
      setError(String(reason));
    }
  };

  if (!open) return null;
  const activeTab: Tab = isMobile ? (mobilePage ?? tab) : tab;
  const openModelsOn = (kind: 'text' | 'image' | 'tts') => {
    setModelsKind(kind);
    setTab('models');
    if (isMobile) setMobilePage('models');
  };
  return (
    <div className={`settings-center${isMobile ? ' mobile-settings' : ''}`} role="dialog" aria-modal="true" {...uia(UIA_IDS.settings.root, 'Parink 设置中心')}>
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
          {activeTab === 'backup' && <BackupPanel notify={notify} />}
          {activeTab === 'logs' && <LogsPanel chatId={chatId} notify={notify} />}
        </main>
      )}
    </div>
  );
}
