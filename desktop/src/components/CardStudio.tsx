import { useEffect, useMemo, useState } from 'react';
import { BookOpen, Braces, ChevronLeft, ChevronRight, Copy, Download, ImageUp, Images, Plus, Save, Search, SlidersHorizontal, Trash2, X, Code2, UserRound } from './icons';
import { open as pickFile, save as saveDialog } from '@tauri-apps/plugin-dialog';
import { api } from '../lib/api';
import { useMobile } from '../lib/useMobile';
import { WorldEntryFields } from './WorldEntryFields';
import { Select } from './Select';
import { Segmented } from './Segmented';
import { StatusLight } from './StatusLight';
import { Switch } from './Switch';
import { MultiSelect } from './MultiSelect';
import { duplicateWorldEntry, filterWorldEntries, parseBinding, primaryName, toggleAdditional, type WorldEntryFilter } from '../lib/worldbook';
import type { CardSettings, CardSummary, CharacterCard, DocumentSummary, HijackMode, ModelProfile, Person, Sheet, StageModels, StageSkills, WorldEntry, WorldbookBinding, WorldbookSummary, WritingSkill } from '../types';

interface Props {
  open: boolean;
  cardId: string | null;
  onClose: () => void;
  onChanged: (summary: CardSummary) => void;
  onReload: () => Promise<void>;
  notify: (message: string) => void;
  onOpenWorldbooks?: () => void;
}

type Tab = 'profile' | 'world' | 'regex' | 'advanced' | 'settings';
const emptyEntry: WorldEntry = {
  id: null, comment: '', keys: [], secondaryKeys: [], content: '', enabled: true,
  constant: false, selective: false, insertionOrder: 100, position: 'before_char',
  raw: { extensions: { depth: 4, role: 0 } },
};

const emptySettings: CardSettings = {
  window: null,
  wordsMin: null,
  wordsMax: null,
  person: null,
  checks: null,
  summaryEvery: null,
  frequencies: {},
  autoIllustrate: null,
  profile: null,
  imageProfile: null,
  imageStyle: null,
  imageBudget: null,
  imageSeed: null,
  appearances: {},
  stageSkills: { plan: null, write: null, update: null, review: null, image: null },
  script: null,
  scriptStep: null,
  stageModels: { plan: null, write: null, update: null, review: null, image: null },
};

const builtinStyleNames = ['默认', '厚涂', '水彩', '写实', '像素'];

const stageModelKeys: Array<{ key: keyof StageModels; label: string }> = [
  { key: 'plan', label: '构思' },
  { key: 'write', label: '正文' },
  { key: 'update', label: '填表' },
  { key: 'review', label: '评审' },
  { key: 'image', label: '插图' },
];

function sameValue(a: unknown, b: unknown): boolean {
  return (a ?? null) === (b ?? null);
}

function sameStringList(a?: string[] | null, b?: string[] | null): boolean {
  if (a == null && b == null) return true;
  if (a == null || b == null) return false;
  return a.length === b.length && a.every((v, i) => v === b[i]);
}

function sameStringRecord(a?: Record<string, string> | null, b?: Record<string, string> | null): boolean {
  const left = a ?? {};
  const right = b ?? {};
  const keys = new Set([...Object.keys(left), ...Object.keys(right)]);
  return [...keys].every((key) => (left[key] ?? '') === (right[key] ?? ''));
}

function normalizeFrequencies(map?: Record<string, number> | null): Record<string, number> {
  const out: Record<string, number> = {};
  for (const [key, value] of Object.entries(map ?? {})) {
    if (typeof value === 'number' && Number.isFinite(value) && value > 0) {
      out[key] = Math.trunc(value);
    }
  }
  return out;
}

/** 保存后回读校验：逐字段比对，返回不一致字段的中文标签。 */
function diffSettings(saved: CardSettings, reread: CardSettings): string[] {
  const labels: Record<string, string> = {
    window: '窗口层数', wordsMin: '篇幅下限', wordsMax: '篇幅上限', person: '人称',
    checks: '检定开关', summaryEvery: '纪要周期', autoIllustrate: '自动配图',
    profile: '工作台改造版', imageProfile: '插图服务', imageStyle: '插图画风',
    imageBudget: '配图预算', imageSeed: '固定角色种子',
    script: '绑定剧本', scriptStep: '剧本步长',
  };
  const diff: string[] = [];
  for (const key of Object.keys(labels) as Array<keyof CardSettings>) {
    if (!sameValue(saved[key], reread[key])) diff.push(labels[key]);
  }
  const savedFreqs = normalizeFrequencies(saved.frequencies);
  const rereadFreqs = normalizeFrequencies(reread.frequencies);
  const freqKeys = new Set([...Object.keys(savedFreqs), ...Object.keys(rereadFreqs)]);
  if ([...freqKeys].some((key) => savedFreqs[key] !== rereadFreqs[key])) {
    diff.push('逐表频率');
  }
  if (!sameStringRecord(saved.appearances, reread.appearances)) {
    diff.push('角色外貌库');
  }
  for (const stage of stageModelKeys.map((item) => item.key)) {
    if (!sameValue(saved.stageModels?.[stage], reread.stageModels?.[stage])) diff.push(`阶段模型 · ${stage}`);
    if (!sameStringList(saved.stageSkills?.[stage], reread.stageSkills?.[stage])) diff.push(`阶段 Skill · ${stage}`);
  }
  return diff;
}

export function CardStudio({ open, cardId, onClose, onChanged, onReload, notify, onOpenWorldbooks }: Props) {
  const isMobile = useMobile();
  const [card, setCard] = useState<CharacterCard | null>(null);
  const [tab, setTab] = useState<Tab>('profile');
  const [mobilePage, setMobilePage] = useState<'root' | Tab>('root');
  const [mobileSub, setMobileSub] = useState<null | 'words' | 'models' | 'freqs'>(null);
  const [fields, setFields] = useState<Record<string, string>>({});
  const [bookName, setBookName] = useState('');
  const [scanDepth, setScanDepth] = useState(2);
  const [tokenBudget, setTokenBudget] = useState(0);
  const [recursive, setRecursive] = useState(false);
  const [entries, setEntries] = useState<WorldEntry[]>([]);
  const [selected, setSelected] = useState(0);
  const [bookBinding, setBookBinding] = useState<WorldbookBinding>({ primary: null, additional: [] });
  const [worldbooks, setWorldbooks] = useState<WorldbookSummary[]>([]);
  const [regexJson, setRegexJson] = useState('[]');
  const [advanced, setAdvanced] = useState('{}');
  const [error, setError] = useState('');
  const entry = entries[selected] ?? null;

  // ---- 卡级设置 / 封面 / 导出 ----
  const [settings, setSettings] = useState<CardSettings>(emptySettings);
  const [cardSheets, setCardSheets] = useState<Sheet[]>([]);
  const [profiles, setProfiles] = useState<ModelProfile[]>([]);
  const [writingCatalog, setWritingCatalog] = useState<WritingSkill[]>([]);
  const [writingEnabled, setWritingEnabled] = useState<string[]>([]);
  const [styleNames, setStyleNames] = useState<string[]>(builtinStyleNames);
  const [navOpen, setNavOpen] = useState(false);
  const [coverUrl, setCoverUrl] = useState<string | null>(null);
  const [settingsBusy, setSettingsBusy] = useState(false);
  const [settingsMessage, setSettingsMessage] = useState('');
  const [actionMessage, setActionMessage] = useState('');
  const [coverBusy, setCoverBusy] = useState(false);
  const [galleryImages, setGalleryImages] = useState<DocumentSummary[]>([]);
  const [galleryPickOpen, setGalleryPickOpen] = useState(false);
  const [worldSearch, setWorldSearch] = useState('');
  const [worldFilter, setWorldFilter] = useState<WorldEntryFilter>('all');
  const filteredEntries = useMemo(() => filterWorldEntries(entries, worldSearch, worldFilter), [entries, worldSearch, worldFilter]);

  useEffect(() => {
    if (!open || !cardId) return;
    setError(''); setTab('profile'); setMobilePage('root'); setMobileSub(null); setActionMessage(''); setSettingsMessage('');
    void api.readCard(cardId).then((next) => {
      setCard(next);
      setFields({
        name: next.name, description: next.description, personality: next.personality,
        scenario: next.scenario, firstMes: next.firstMes, mesExample: next.mesExample,
        systemPrompt: next.systemPrompt, postHistoryInstructions: next.postHistoryInstructions,
        creatorNotes: next.creatorNotes, creator: next.creator, characterVersion: next.characterVersion,
      });
      setBookName(next.book?.name ?? '');
      setScanDepth(next.book?.scanDepth ?? 2);
      setTokenBudget(next.book?.tokenBudget ?? 0);
      setRecursive(next.book?.recursive ?? false);
      setEntries(next.book?.entries ?? []);
      setSelected(0);
      const extensions = next.extensions ?? {};
      setRegexJson(JSON.stringify(extensions.regex_scripts ?? [], null, 2));
      setAdvanced(JSON.stringify(extensions, null, 2));
    }).catch((reason) => setError(String(reason)));
    void api.cardSettingsGet(cardId).then((next) => {
      if (!next) return;
      const normalized: CardSettings = {
        ...emptySettings,
        ...next,
        frequencies: { ...(next.frequencies ?? {}) },
        appearances: { ...(next.appearances ?? {}) },
        stageSkills: { ...emptySettings.stageSkills, ...(next.stageSkills ?? {}) },
        stageModels: { ...emptySettings.stageModels, ...(next.stageModels ?? {}) },
      };
      setSettings(normalized);
    }).catch((reason) => setSettingsMessage(`读取卡级设置失败：${String(reason)}`));
    if (typeof api.listWritingSkills === 'function') {
      void api.listWritingSkills().then((res) => {
        setWritingCatalog(res.catalog ?? []);
        setWritingEnabled(res.enabled ?? []);
      }).catch(() => { setWritingCatalog([]); setWritingEnabled([]); });
    }
    if (typeof api.listImageStyles === 'function') {
      void api.listImageStyles().then((presets) => {
        const merged = Array.from(new Set([...builtinStyleNames, ...presets.map((p) => p.name).filter(Boolean)]));
        setStyleNames(merged);
      }).catch(() => setStyleNames(builtinStyleNames));
    }
    const loadActiveSheets = async (): Promise<Sheet[]> => {
      if (typeof api.listSheets !== 'function' || typeof api.sheetDetail !== 'function') return [];
      const list = await api.listSheets();
      const active = list.find((item) => item.active);
      return active ? await api.sheetDetail(active.name) : [];
    };
    const loadCardSheets = typeof api.workbenchProfile === 'function'
      ? api.workbenchProfile(cardId).then((profile) => profile?.sheets?.length ? profile.sheets : loadActiveSheets())
      : loadActiveSheets();
    void loadCardSheets.then(setCardSheets).catch(() => setCardSheets([]));
    void api.listProfiles().then(setProfiles).catch(() => setProfiles([]));
    void api.cardCover(cardId).then(setCoverUrl).catch(() => setCoverUrl(null));
    void api.getWorldbookBinding(cardId).then((binding) => setBookBinding(parseBinding(binding)))
      .catch((reason) => setActionMessage(`读取世界书绑定失败：${String(reason)}`));
    void api.listWorldbooks().then(setWorldbooks).catch(() => setWorldbooks([]));
  }, [open, cardId]);

  if (!open || !card || !cardId) return null;

  const saveFields = async () => {
    try {
      const summary = await api.updateCardFields(cardId, fields);
      onChanged(summary); await onReload(); notify('角色卡档案已保存');
    } catch (reason) { setError(String(reason)); }
  };
  const saveBook = async () => {
    try {
      const summary = await api.updateCardBook(cardId, entries, bookName, scanDepth, tokenBudget, recursive);
      onChanged(summary); await onReload(); notify('世界书已保存到角色卡');
    } catch (reason) { setError(String(reason)); }
  };
  const saveRegex = async () => {
    try {
      const parsed = JSON.parse(regexJson || '[]');
      const extensions = { ...(card.extensions ?? {}), regex_scripts: parsed };
      const summary = await api.updateCardExtensions(cardId, extensions);
      onChanged(summary); await onReload(); notify('正则/卡内脚本配置已保存');
    } catch (reason) { setError(String(reason)); }
  };
  const saveAdvanced = async () => {
    try {
      const parsed = JSON.parse(advanced || '{}');
      const summary = await api.updateCardExtensions(cardId, parsed);
      onChanged(summary); await onReload(); notify('扩展 JSON 已保存');
    } catch (reason) { setError(String(reason)); }
  };
  const patchEntry = (patch: Partial<WorldEntry>) => {
    setEntries((current) => current.map((item, index) => index === selected ? { ...item, ...patch } : item));
  };
  const toggleBinding = async (name: string) => {
    if (!cardId) return;
    const previous = bookBinding;
    const next = toggleAdditional(previous, name);
    setBookBinding(next);
    try {
      setBookBinding(parseBinding(await api.setWorldbookBinding(cardId, next)));
      notify(`已${next.additional.includes(name) ? '挂载' : '取下'}附加世界书「${name}」`);
    } catch (reason) {
      setBookBinding(previous);
      setError(`保存世界书绑定失败：${String(reason)}`);
    }
  };

  // ---- 卡级设置 ----
  const setNumber = (key: 'window' | 'wordsMin' | 'wordsMax' | 'summaryEvery', raw: string) => {
    setSettings((current) => ({ ...current, [key]: raw === '' ? null : Number(raw) }));
  };
  const setSheetFrequency = (sheetName: string, raw: string) => {
    setSettings((current) => {
      const next = { ...(current.frequencies ?? {}) };
      if (raw === '') {
        delete next[sheetName];
      } else {
        const parsed = Math.trunc(Number(raw));
        if (!Number.isFinite(parsed) || parsed <= 0) delete next[sheetName];
        else next[sheetName] = Math.min(100, parsed);
      }
      return { ...current, frequencies: next };
    });
  };
  const setStageModel = (stage: keyof StageModels, value: string) => {
    setSettings((current) => ({
      ...current,
      stageModels: { ...(current.stageModels ?? {}), [stage]: value === '' ? null : value },
    }));
  };
  const setStageSkillList = (stage: keyof StageSkills, nextValues: string[] | null) => {
    setSettings((current) => ({
      ...current,
      stageSkills: { ...(current.stageSkills ?? {}), [stage]: nextValues },
    }));
  };
  const saveSettings = async () => {
    setSettingsBusy(true); setSettingsMessage('');
    try {
      await api.cardSettingsSave(cardId, settings);
      const reread = await api.cardSettingsGet(cardId);
      const diff = diffSettings(settings, reread);
      if (diff.length > 0) {
        setSettingsMessage(`回读校验不一致（${diff.join('、')}），请检查后重试。`);
      } else {
        const normalized: CardSettings = {
          ...emptySettings,
          ...reread,
          frequencies: { ...(reread.frequencies ?? {}) },
          appearances: { ...(reread.appearances ?? {}) },
          stageSkills: { ...emptySettings.stageSkills, ...(reread.stageSkills ?? {}) },
          stageModels: { ...emptySettings.stageModels, ...(reread.stageModels ?? {}) },
        };
        setSettings(normalized);
        notify('卡级设置已保存，回读校验一致');
      }
    } catch (reason) {
      setSettingsMessage(`保存失败：${String(reason)}`);
    } finally {
      setSettingsBusy(false);
    }
  };

  // ---- 导出 / 封面 ----
  const refreshCover = async () => {
    const url = await api.cardCover(cardId);
    setCoverUrl(url);
  };
  const exportCardFile = async () => {
    const safeName = (card.name || 'card').replace(/[\\/:*?"<>|]/g, '_');
    const path = await saveDialog({
      defaultPath: `${safeName}.json`,
      filters: [{ name: '角色卡 JSON（可回灌 Android）', extensions: ['json'] }],
    });
    if (!path) return;
    try {
      await api.exportCard(cardId, path);
      const bytes = new TextEncoder().encode(JSON.stringify(card.raw ?? {}, null, 2)).length;
      const sizeText = bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(2)} MB` : `${(bytes / 1024).toFixed(1)} KB`;
      setActionMessage(`已导出到 ${path}（约 ${sizeText}，${bytes} 字节）`);
      notify('角色卡已导出');
    } catch (reason) {
      setActionMessage(`导出失败：${String(reason)}`);
    }
  };
  const pickLocalCover = async () => {
    const path = await pickFile({ multiple: false, filters: [{ name: '封面图片', extensions: ['png', 'jpg', 'jpeg', 'webp'] }] });
    if (!path) return;
    setCoverBusy(true); setActionMessage('');
    try {
      await api.importCardCover(cardId, path);
      await refreshCover();
      notify('封面已更换');
    } catch (reason) {
      setActionMessage(`封面更换失败：${String(reason)}`);
    } finally {
      setCoverBusy(false);
    }
  };
  const openGalleryPicker = async () => {
    setGalleryPickOpen((openValue) => !openValue);
    if (!galleryPickOpen) {
      try { setGalleryImages(await api.listGallery()); }
      catch (reason) { setActionMessage(`读取图库失败：${String(reason)}`); }
    }
  };
  const pickGalleryCover = async (imageId: string) => {
    try {
      await api.setCardCover(cardId, imageId);
      await refreshCover();
      setGalleryPickOpen(false);
      notify('已选用图库图片作为封面');
    } catch (reason) {
      setActionMessage(`设置封面失败：${String(reason)}`);
    }
  };

  const switchTab = (next: Tab) => { setTab(next); setNavOpen(false); };

  const wordsLabel = settings.wordsMin || settings.wordsMax
    ? `${settings.wordsMin ?? 0}–${settings.wordsMax ?? '不限'} 字`
    : '不限';
  const personLabel = settings.person === 'first' ? '第一人称' : settings.person === 'third' ? '第三人称' : '默认';
  const stageOverrideCount = stageModelKeys.filter(({ key }) => Boolean(settings.stageModels?.[key])).length;
  const freqNames = Array.from(new Set([
    ...cardSheets.map((sheet) => sheet.name),
    ...Object.keys(settings.frequencies ?? {}),
  ]));
  const stepNum = (key: 'window' | 'summaryEvery', delta: number, fallback: number, min: number, max: number) => {
    setSettings((current) => {
      const base = current[key] ?? fallback;
      const next = Math.max(min, Math.min(max, base + delta));
      return { ...current, [key]: next };
    });
  };

  if (isMobile) {
    const pageTitle = mobilePage === 'root'
      ? card.name
      : mobilePage === 'settings'
        ? '卡级设置'
        : mobilePage === 'profile'
          ? '角色档案'
          : mobilePage === 'world'
            ? '世界书'
            : mobilePage === 'regex'
              ? '正则 / 脚本'
              : '高级 JSON';
    const onBack = () => {
      if (mobileSub) { setMobileSub(null); return; }
      if (mobilePage !== 'root') { setMobilePage('root'); return; }
      onClose();
    };
    const WORDS_PRESETS: Array<{ label: string; min: number | null; max: number | null }> = [
      { label: '不限', min: null, max: null },
      { label: '500–900 字', min: 500, max: 900 },
      { label: '800–1500 字', min: 800, max: 1500 },
      { label: '1500–2500 字', min: 1500, max: 2500 },
    ];
    return (
      <div className="mobile-push-page" role="dialog" aria-modal="true" aria-label="角色卡编辑">
        <header className="mobile-appbar">
          <button type="button" className="icon-button" aria-label="返回" onClick={onBack}>
            <ChevronLeft size={20} />
          </button>
          <h2>{pageTitle}</h2>
          <div className="mobile-appbar-actions">
            {mobilePage === 'settings' && (
              <button type="button" className="text-button mobile-save-btn" disabled={settingsBusy} onClick={() => void saveSettings()}>
                {settingsBusy ? '保存中…' : '保存'}
              </button>
            )}
            {mobilePage === 'profile' && (
              <button type="button" className="text-button mobile-save-btn" onClick={() => void saveFields()}>保存</button>
            )}
            {mobilePage === 'world' && (
              <button type="button" className="text-button mobile-save-btn" onClick={() => void saveBook()}>保存</button>
            )}
            {mobilePage === 'regex' && (
              <button type="button" className="text-button mobile-save-btn" onClick={() => void saveRegex()}>保存</button>
            )}
            {mobilePage === 'advanced' && (
              <button type="button" className="text-button mobile-save-btn" onClick={() => void saveAdvanced()}>保存</button>
            )}
          </div>
        </header>

        {error && <p className="error-banner">{error}<button onClick={() => setError('')}>×</button></p>}
        {settingsMessage && <p className="error-banner">{settingsMessage}<button onClick={() => setSettingsMessage('')}>×</button></p>}

        {mobilePage === 'root' && (
          <div className="mobile-push-body">
            <div className="mobile-card-hero">
              <span className="card-avatar" style={{ width: 50, height: 62, flex: '0 0 auto' }}>
                {coverUrl ? <img src={coverUrl} alt="卡封面" /> : card.name.slice(0, 1)}
              </span>
              <div className="mobile-card-hero-info">
                <strong>{card.name}</strong>
                <small>{card.creator || '未知作者'} · {card.spec.toUpperCase()}</small>
                <div className="mobile-card-hero-actions">
                  <button type="button" className="secondary" onClick={() => void exportCardFile()}><Download size={13} />导出 JSON</button>
                  <button type="button" className="secondary" disabled={coverBusy} onClick={() => void pickLocalCover()}><ImageUp size={13} />换封面</button>
                </div>
              </div>
            </div>
            {actionMessage && <p className="key-import-note" style={{ margin: '0 16px 8px' }}>{actionMessage}</p>}

            <div className="k-group">
              <button type="button" className="k-row" onClick={() => setMobilePage('settings')}>
                <span className="k-row-left">
                  <span className="k-row-title">卡级设置</span>
                  <span className="k-row-sub">{personLabel} · {wordsLabel} · {settings.autoIllustrate ? '自动配图开' : '自动配图关'}</span>
                </span>
                <span className="k-row-right"><ChevronRight size={16} /></span>
              </button>
              <button type="button" className="k-row" onClick={() => setMobilePage('profile')}>
                <span className="k-row-left">
                  <span className="k-row-title">档案与开场白</span>
                  <span className="k-row-sub">描述、性格、开场白与提示词</span>
                </span>
                <span className="k-row-right"><ChevronRight size={16} /></span>
              </button>
              <button type="button" className="k-row" onClick={() => setMobilePage('world')}>
                <span className="k-row-left">
                  <span className="k-row-title">世界书</span>
                  <span className="k-row-sub">{bookName || '卡内世界书与附加挂载'}</span>
                </span>
                <span className="k-row-right"><span className="k-row-val">{entries.length} 条</span><ChevronRight size={16} /></span>
              </button>
              <button type="button" className="k-row" onClick={() => setMobilePage('regex')}>
                <span className="k-row-left"><span className="k-row-title">正则 / 脚本</span></span>
                <span className="k-row-right"><ChevronRight size={16} /></span>
              </button>
              <button type="button" className="k-row" onClick={() => setMobilePage('advanced')}>
                <span className="k-row-left"><span className="k-row-title">高级 JSON</span></span>
                <span className="k-row-right"><ChevronRight size={16} /></span>
              </button>
            </div>
          </div>
        )}

        {mobilePage === 'settings' && (
          <div className="mobile-push-body">
            <div className="k-group">
              <div className="k-row">
                <span className="k-row-title">历史窗口</span>
                <div className="k-stepper">
                  <button type="button" aria-label="减少历史窗口" onClick={() => stepNum('window', -1, 12, 1, 200)}>−</button>
                  <span>{settings.window != null ? `${settings.window} 轮` : '默认'}</span>
                  <button type="button" aria-label="增加历史窗口" onClick={() => stepNum('window', 1, 12, 1, 200)}>+</button>
                </div>
              </div>
              <div className="k-row">
                <span className="k-row-title">纪要周期</span>
                <div className="k-stepper">
                  <button type="button" aria-label="减少纪要周期" onClick={() => stepNum('summaryEvery', -1, 5, 1, 100)}>−</button>
                  <span>{settings.summaryEvery != null ? `${settings.summaryEvery} 层` : '默认'}</span>
                  <button type="button" aria-label="增加纪要周期" onClick={() => stepNum('summaryEvery', 1, 5, 1, 100)}>+</button>
                </div>
              </div>
              <button type="button" className="k-row" onClick={() => setMobileSub('words')}>
                <span className="k-row-title">篇幅范围</span>
                <span className="k-row-right"><span className="k-row-val">{wordsLabel}</span><ChevronRight size={16} /></span>
              </button>
              <div className="k-row">
                <span className="k-row-title">叙述人称</span>
                <Segmented
                  value={settings.person ?? ''}
                  ariaLabel="叙述人称"
                  onChange={(val) => setSettings({ ...settings, person: (val === '' ? null : val) as Person | null })}
                  options={[
                    { value: '', label: '默认' },
                    { value: 'first', label: '第一' },
                    { value: 'third', label: '第三' },
                  ]}
                />
              </div>
              <div className="k-row">
                <span className="k-row-title">抢话与转述</span>
                <Segmented
                  value={settings.hijack ?? 'forbid'}
                  ariaLabel="抢话与转述"
                  onChange={(val) => setSettings({ ...settings, hijack: (val === 'forbid' ? null : val) as HijackMode | null })}
                  options={[
                    { value: 'forbid', label: '严禁抢话' },
                    { value: 'allow', label: '允许补全' },
                  ]}
                />
              </div>
            </div>

            <div className="k-group">
              <label className="k-row">
                <span className="k-row-title">检定规则注入</span>
                <Switch label="检定规则注入" checked={settings.checks === true} onChange={(checked) => setSettings({ ...settings, checks: checked })} />
              </label>
              <label className="k-row">
                <span className="k-row-title">工作台改造版</span>
                <Switch label="工作台改造版" checked={settings.profile !== false} onChange={(checked) => setSettings({ ...settings, profile: checked })} />
              </label>
              <label className="k-row">
                <span className="k-row-title">自动配图</span>
                <Switch label="自动配图" checked={settings.autoIllustrate === true} onChange={(checked) => setSettings({ ...settings, autoIllustrate: checked })} />
              </label>
              {settings.autoIllustrate === true && (
                <div className="k-row">
                  <span className="k-row-title">插图预设</span>
                  <div style={{ minWidth: 152 }}>
                    <Select
                      ariaLabel="插图预设"
                      value={settings.imageStyle ?? ''}
                      onChange={(val) => setSettings({ ...settings, imageStyle: val === '' ? null : val })}
                      options={[
                        { value: '', label: '跟随全局预设' },
                        ...styleNames.map((name) => ({ value: name, label: name })),
                      ]}
                    />
                  </div>
                </div>
              )}
            </div>

            <div className="k-group">
              <button type="button" className="k-row" onClick={() => setMobileSub('models')}>
                <span className="k-row-title">分阶段模型</span>
                <span className="k-row-right">
                  <span className="k-row-val">{stageOverrideCount > 0 ? `已覆盖 ${stageOverrideCount} 项` : '跟随全局'}</span>
                  <ChevronRight size={16} />
                </span>
              </button>
              {freqNames.length > 0 && (
                <button type="button" className="k-row" onClick={() => setMobileSub('freqs')}>
                  <span className="k-row-title">逐表更新频率</span>
                  <span className="k-row-right">
                    <span className="k-row-val">{freqNames.length} 张表</span>
                    <ChevronRight size={16} />
                  </span>
                </button>
              )}
            </div>
          </div>
        )}

        {mobilePage === 'profile' && (
          <div className="mobile-push-body mobile-form-pad">
            <div className="settings-form">
              <label>名字<input value={fields.name ?? ''} onChange={(event) => setFields({ ...fields, name: event.target.value })} /></label>
              <label>作者<input value={fields.creator ?? ''} onChange={(event) => setFields({ ...fields, creator: event.target.value })} /></label>
              <label>描述 / 设定<textarea rows={8} value={fields.description ?? ''} onChange={(event) => setFields({ ...fields, description: event.target.value })} /></label>
              <label>性格<textarea rows={4} value={fields.personality ?? ''} onChange={(event) => setFields({ ...fields, personality: event.target.value })} /></label>
              <label>场景<textarea rows={4} value={fields.scenario ?? ''} onChange={(event) => setFields({ ...fields, scenario: event.target.value })} /></label>
              <label>主开场白<textarea rows={6} value={fields.firstMes ?? ''} onChange={(event) => setFields({ ...fields, firstMes: event.target.value })} /></label>
              <label>系统提示词 / main<textarea rows={4} value={fields.systemPrompt ?? ''} onChange={(event) => setFields({ ...fields, systemPrompt: event.target.value })} /></label>
            </div>
          </div>
        )}

        {mobilePage === 'world' && (
          <div className="mobile-push-body mobile-form-pad">
            <div className="settings-form">
              <label>世界书名<input value={bookName} onChange={(event) => setBookName(event.target.value)} /></label>
              <div className="world-search-row">
                <Search size={14} />
                <input value={worldSearch} onChange={(event) => setWorldSearch(event.target.value)} placeholder="搜索条目" />
              </div>
              <div className="k-group" style={{ margin: 0 }}>
                {filteredEntries.map(({ entry: item, index }) => (
                  <button key={index} type="button" className="k-row" onClick={() => setSelected(index)}>
                    <span className="k-row-left">
                      <span className="k-row-title">{item.comment || item.keys.join(', ') || `条目 ${index + 1}`}</span>
                      <span className="k-row-sub">{item.keys.slice(0, 3).join(' · ') || '常驻 / 无关键词'}</span>
                    </span>
                    <StatusLight iconOnly light={!item.enabled ? 'off' : item.constant ? 'blue' : 'green'} />
                  </button>
                ))}
              </div>
              {entry && <WorldEntryFields entry={entry} onPatch={patchEntry} />}
            </div>
          </div>
        )}

        {mobilePage === 'regex' && (
          <div className="mobile-push-body mobile-form-pad">
            <div className="settings-form">
              <textarea className="mono-editor" rows={16} value={regexJson} onChange={(event) => setRegexJson(event.target.value)} />
            </div>
          </div>
        )}

        {mobilePage === 'advanced' && (
          <div className="mobile-push-body mobile-form-pad">
            <div className="settings-form">
              <textarea className="mono-editor" rows={16} value={advanced} onChange={(event) => setAdvanced(event.target.value)} />
            </div>
          </div>
        )}

        {mobileSub === 'words' && (
          <div className="mobile-sheet-backdrop" onClick={() => setMobileSub(null)}>
            <div className="mobile-bottom-sheet" onClick={(event) => event.stopPropagation()}>
              <div className="mobile-sheet-handle" />
              <div className="mobile-subsheet-head">
                <strong>篇幅范围（字符）</strong>
                <button type="button" className="icon-button" aria-label="关闭" onClick={() => setMobileSub(null)}><X size={17} /></button>
              </div>
              <div className="mobile-subsheet-body">
                <div className="mobile-chip-row">
                  {WORDS_PRESETS.map((preset) => {
                    const active = (settings.wordsMin ?? null) === preset.min && (settings.wordsMax ?? null) === preset.max;
                    return (
                      <button
                        key={preset.label}
                        type="button"
                        className={`mobile-chip-btn${active ? ' active' : ''}`}
                        onClick={() => setSettings({ ...settings, wordsMin: preset.min, wordsMax: preset.max })}
                      >
                        {preset.label}
                      </button>
                    );
                  })}
                </div>
                <div className="range-pair" style={{ marginTop: 12 }}>
                  <input type="number" min="0" max="20000" placeholder="下限" aria-label="篇幅下限" value={settings.wordsMin ?? ''} onChange={(event) => setNumber('wordsMin', event.target.value)} />
                  <span>—</span>
                  <input type="number" min="0" max="20000" placeholder="上限" aria-label="篇幅上限" value={settings.wordsMax ?? ''} onChange={(event) => setNumber('wordsMax', event.target.value)} />
                </div>
              </div>
            </div>
          </div>
        )}

        {mobileSub === 'models' && (
          <div className="mobile-sheet-backdrop" onClick={() => setMobileSub(null)}>
            <div className="mobile-bottom-sheet" onClick={(event) => event.stopPropagation()}>
              <div className="mobile-sheet-handle" />
              <div className="mobile-subsheet-head">
                <strong>分阶段模型</strong>
                <button type="button" className="icon-button" aria-label="关闭" onClick={() => setMobileSub(null)}><X size={17} /></button>
              </div>
              <div className="mobile-subsheet-body">
                {stageModelKeys.map(({ key, label }) => (
                  <label key={key} style={{ display: 'flex', flexDirection: 'column', gap: 6, marginBottom: 10 }}>
                    <span className="k-row-sub">{label}阶段模型</span>
                    <Select
                      value={settings.stageModels?.[key] ?? ''}
                      ariaLabel={`${label}阶段模型`}
                      onChange={(val) => setStageModel(key, val)}
                      options={[
                        { value: '', label: '跟随全局选中模型' },
                        ...profiles.map((profile) => ({
                          value: profile.id,
                          label: `${profile.serviceName ? `${profile.serviceName} · ` : ''}${profile.model || profile.name}`,
                        })),
                      ]}
                    />
                  </label>
                ))}
              </div>
            </div>
          </div>
        )}

        {mobileSub === 'freqs' && (
          <div className="mobile-sheet-backdrop" onClick={() => setMobileSub(null)}>
            <div className="mobile-bottom-sheet" onClick={(event) => event.stopPropagation()}>
              <div className="mobile-sheet-handle" />
              <div className="mobile-subsheet-head">
                <strong>逐表更新频率覆盖</strong>
                <button type="button" className="icon-button" aria-label="关闭" onClick={() => setMobileSub(null)}><X size={17} /></button>
              </div>
              <div className="mobile-subsheet-body">
                <div className="k-group" style={{ margin: 0 }}>
                  {freqNames.map((name) => {
                    const sheet = cardSheets.find((item) => item.name === name);
                    const overrideVal = settings.frequencies?.[name];
                    const placeholder = sheet?.frequency && sheet.frequency > 0
                      ? `每 ${sheet.frequency} 层`
                      : sheet?.periodic
                        ? `每 ${settings.summaryEvery ?? 5} 层`
                        : '每 1 层';
                    return (
                      <div key={name} className="k-row">
                        <span className="k-row-title">{name}</span>
                        <input
                          type="number"
                          min="1"
                          max="100"
                          style={{ width: 96, height: 32, textAlign: 'right' }}
                          value={overrideVal && overrideVal > 0 ? overrideVal : ''}
                          placeholder={placeholder}
                          aria-label={`${name} 频率覆盖`}
                          onChange={(event) => setSheetFrequency(name, event.target.value)}
                        />
                      </div>
                    );
                  })}
                </div>
              </div>
            </div>
          </div>
        )}
      </div>
    );
  }

  return <div className="card-studio-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
    <section className="card-studio" role="dialog" aria-modal="true" aria-label="角色卡编辑">
      {navOpen && <div className="card-studio-nav-backdrop" onClick={() => setNavOpen(false)} />}
      <aside className={`card-studio-rail${navOpen ? ' open' : ''}`}>
        <header><h1>{card.name}</h1><p>{card.creator || '未知作者'} · {card.spec.toUpperCase()}</p></header>
        <nav>
          <button className={tab === 'profile' ? 'active' : ''} onClick={() => switchTab('profile')}><UserRound size={16} /><span>档案</span></button>
          <button className={tab === 'settings' ? 'active' : ''} onClick={() => switchTab('settings')}><SlidersHorizontal size={16} /><span>卡级设置</span></button>
          <button className={tab === 'world' ? 'active' : ''} onClick={() => switchTab('world')}><BookOpen size={16} /><span>世界书</span><small>{entries.length}</small></button>
          <button className={tab === 'regex' ? 'active' : ''} onClick={() => switchTab('regex')}><Code2 size={16} /><span>正则 / 脚本</span></button>
          <button className={tab === 'advanced' ? 'active' : ''} onClick={() => switchTab('advanced')}><Braces size={16} /><span>高级 JSON</span></button>
        </nav>
        <footer><button onClick={onClose}><X size={15} />关闭</button></footer>
      </aside>
      <main className="card-studio-main">
        <header className="settings-title"><div className="settings-title-left"><button type="button" className="icon-button mobile-drawer-trigger" aria-label="展开导航" onClick={() => setNavOpen((v) => !v)}><SlidersHorizontal size={17} /></button><h2>{tab === 'profile' ? '角色档案' : tab === 'settings' ? '卡级设置' : tab === 'world' ? '世界书编辑器' : tab === 'regex' ? '正则与卡内脚本' : '扩展 JSON'}</h2></div><button className="icon-button" onClick={onClose}><X size={19} /></button></header>
        {error && <p className="error-banner">{error}<button onClick={() => setError('')}>×</button></p>}
        {tab === 'profile' && <div className="card-studio-scroll two-column">
          <div className="settings-form">
            <h3>基础档案</h3>
            <div className="form-grid two"><label>名字<input value={fields.name ?? ''} onChange={(event) => setFields({ ...fields, name: event.target.value })} /></label><label>作者<input value={fields.creator ?? ''} onChange={(event) => setFields({ ...fields, creator: event.target.value })} /></label></div>
            <label>描述 / 设定<textarea rows={12} value={fields.description ?? ''} onChange={(event) => setFields({ ...fields, description: event.target.value })} /></label>
            <div className="form-grid two"><label>性格<textarea rows={5} value={fields.personality ?? ''} onChange={(event) => setFields({ ...fields, personality: event.target.value })} /></label><label>场景<textarea rows={5} value={fields.scenario ?? ''} onChange={(event) => setFields({ ...fields, scenario: event.target.value })} /></label></div>
            <button className="primary" onClick={() => void saveFields()}><Save size={15} />保存档案</button>
          </div>
          <div className="settings-form">
            <h3>对话指令</h3>
            <label>主开场白<textarea rows={7} value={fields.firstMes ?? ''} onChange={(event) => setFields({ ...fields, firstMes: event.target.value })} /></label>
            <label>文风示例<textarea rows={7} value={fields.mesExample ?? ''} onChange={(event) => setFields({ ...fields, mesExample: event.target.value })} /></label>
            <label>系统提示词 / main<textarea rows={5} value={fields.systemPrompt ?? ''} onChange={(event) => setFields({ ...fields, systemPrompt: event.target.value })} /></label>
            <label>历史后指令 / jailbreak<textarea rows={5} value={fields.postHistoryInstructions ?? ''} onChange={(event) => setFields({ ...fields, postHistoryInstructions: event.target.value })} /></label>
          </div>
        </div>}
        {tab === 'settings' && <div className="card-studio-scroll">
          <div className="settings-form">
            <div className="card-cover-strip">
              <span className="card-avatar" style={{ width: 48, height: 58, flex: '0 0 auto' }}>
                {coverUrl ? <img src={coverUrl} alt="卡封面" /> : card.name.slice(0, 1)}
              </span>
              <div className="card-cover-actions">
                <button className="secondary" onClick={() => void exportCardFile()}><Download size={14} />导出 JSON</button>
                <button className="secondary" disabled={coverBusy} onClick={() => void pickLocalCover()}><ImageUp size={14} />更换封面</button>
                <button className="secondary" onClick={() => void openGalleryPicker()}><Images size={14} />图库选封面</button>
              </div>
            </div>
            {actionMessage && <p className="key-import-note">{actionMessage}</p>}
            {galleryPickOpen && <>
              {galleryImages.length === 0 ? <p className="muted">图库暂无独立生成图。</p> : (
                <div className="gallery-grid">{galleryImages.map((item) => <CoverGalleryThumb key={item.id} item={item} onPick={() => void pickGalleryCover(item.id)} />)}</div>
              )}
            </>}
            <h3>卡级生成设置</h3>
            <div className="form-grid two">
              <label>历史窗口（最近 N 层）<input type="number" min="1" max="200" value={settings.window ?? ''} onChange={(event) => setNumber('window', event.target.value)} /></label>
              <label>纪要周期（层）<input type="number" min="1" max="100" value={settings.summaryEvery ?? ''} onChange={(event) => setNumber('summaryEvery', event.target.value)} /></label>
              <label className="sheet-field-full">篇幅范围（字符）<div className="range-pair"><input type="number" min="0" max="20000" placeholder="下限" aria-label="篇幅下限" value={settings.wordsMin ?? ''} onChange={(event) => setNumber('wordsMin', event.target.value)} /><span>—</span><input type="number" min="0" max="20000" placeholder="上限" aria-label="篇幅上限" value={settings.wordsMax ?? ''} onChange={(event) => setNumber('wordsMax', event.target.value)} /></div></label>
            </div>
            <label>叙述人称<Segmented
              value={settings.person ?? ''}
              ariaLabel="叙述人称"
              onChange={(val) => setSettings({ ...settings, person: (val === '' ? null : val) as Person | null })}
              options={[
                { value: '', label: '默认（第三人称）' },
                { value: 'first', label: '第一人称' },
                { value: 'third', label: '第三人称' },
              ]}
            /></label>
            <label>抢话与转述<Segmented
              value={settings.hijack ?? 'forbid'}
              ariaLabel="抢话与转述"
              onChange={(val) => setSettings({ ...settings, hijack: (val === 'forbid' ? null : val) as HijackMode | null })}
              options={[
                { value: 'forbid', label: '严禁抢话（默认）' },
                { value: 'allow', label: '允许衔接补全' },
              ]}
            /></label>
            <label className="switch-row"><strong>检定规则注入</strong><Switch label="检定规则注入" checked={settings.checks === true} onChange={(checked) => setSettings({ ...settings, checks: checked })} /></label>
            <label className="switch-row"><strong>工作台改造版</strong><Switch label="工作台改造版" checked={settings.profile !== false} onChange={(checked) => setSettings({ ...settings, profile: checked })} /></label>
            <label className="switch-row"><strong>自动配图</strong><Switch label="自动配图" checked={settings.autoIllustrate === true} onChange={(checked) => setSettings({ ...settings, autoIllustrate: checked })} /></label>
            {settings.autoIllustrate === true && (
              <label>
                插图预设
                <Select
                  ariaLabel="插图预设"
                  value={settings.imageStyle ?? ''}
                  onChange={(val) => setSettings({ ...settings, imageStyle: val === '' ? null : val })}
                  options={[
                    { value: '', label: '跟随全局预设' },
                    ...styleNames.map((name) => ({ value: name, label: name })),
                  ]}
                />
              </label>
            )}
            {(() => {
              const freqNames = Array.from(new Set([
                ...cardSheets.map((sheet) => sheet.name),
                ...Object.keys(settings.frequencies ?? {}),
              ]));
              if (freqNames.length === 0) return null;
              return <>
                <h3>逐表更新频率覆盖</h3>
                <p className="muted">留空跟随表格自身或上方纪要周期；填入层数后，仅对该角色卡覆盖对应表的填表间隔。</p>
                <div className="form-grid two">
                  {freqNames.map((name) => {
                    const sheet = cardSheets.find((item) => item.name === name);
                    const overrideVal = settings.frequencies?.[name];
                    const placeholder = sheet?.frequency && sheet.frequency > 0
                      ? `跟随表（每 ${sheet.frequency} 层）`
                      : sheet?.periodic
                        ? `跟随纪要周期（每 ${settings.summaryEvery ?? 5} 层）`
                        : '跟随默认（每 1 层）';
                    return (
                      <label key={name}>
                        {name}（层）
                        <input
                          type="number"
                          min="1"
                          max="100"
                          value={overrideVal && overrideVal > 0 ? overrideVal : ''}
                          placeholder={placeholder}
                          aria-label={`${name} 频率覆盖`}
                          onChange={(event) => setSheetFrequency(name, event.target.value)}
                        />
                      </label>
                    );
                  })}
                </div>
              </>;
            })()}
            <h3>分阶段模型</h3>
            <div className="form-grid two">
              {stageModelKeys.map(({ key, label }) => <label key={key}>{label}阶段模型<Select
                value={settings.stageModels?.[key] ?? ''}
                ariaLabel={`${label}阶段模型`}
                onChange={(val) => setStageModel(key, val)}
                options={[
                  { value: '', label: '跟随全局选中模型' },
                  ...profiles.map((profile) => ({
                    value: profile.id,
                    label: `${profile.serviceName ? `${profile.serviceName} · ` : ''}${profile.model || profile.name}`,
                  })),
                ]}
              /></label>)}
            </div>
            {writingCatalog.length > 0 && (
              <>
                <h3>分阶段写作 Skill</h3>
                <p className="muted">未单独指定时跟随全局设置；一旦多选覆盖，仅当前卡对应阶段按此处勾选生效。</p>
                <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                  {stageModelKeys.map(({ key, label }) => {
                    const override = settings.stageSkills?.[key];
                    const effective = override ?? writingEnabled.filter((name) => {
                      const found = writingCatalog.find((s) => s.name === name);
                      return (found?.stage || 'write') === key;
                    });
                    return (
                      <div key={key} style={{ border: '1px solid var(--soft-line)', borderRadius: 8, padding: 10 }}>
                        <div className="panel-heading" style={{ marginBottom: 6 }}>
                          <span>{label}阶段 Skill（{override == null ? '跟随全局' : override.length === 0 ? '已关闭' : `已选 ${override.length} 条`}）</span>
                          {override != null && (
                            <button type="button" className="text-button" onClick={() => setStageSkillList(key, null)}>恢复跟随全局</button>
                          )}
                        </div>
                        <MultiSelect
                          variant="compact"
                          ariaLabel={`${label}阶段写作 Skill`}
                          values={effective}
                          options={writingCatalog.map((skill) => ({
                            value: skill.name,
                            label: skill.name,
                            badge: skill.stage || 'write',
                            description: skill.description,
                          }))}
                          onChange={(nextValues) => setStageSkillList(key, nextValues)}
                        />
                      </div>
                    );
                  })}
                </div>
              </>
            )}
            <button className="primary" disabled={settingsBusy} onClick={() => void saveSettings()}><Save size={15} />{settingsBusy ? '保存中…' : '保存卡级设置'}</button>
            {settingsMessage && <p className="error-banner">{settingsMessage}<button onClick={() => setSettingsMessage('')}>×</button></p>}
          </div>
        </div>}
        {tab === 'world' && <div className="world-editor">
          <div className="card-studio-scroll">
            <div className="world-settings"><label>世界书名称<input value={bookName} onChange={(event) => setBookName(event.target.value)} /></label><label>扫描深度<input type="number" min="0" max="20" value={scanDepth} onChange={(event) => setScanDepth(Number(event.target.value))} /></label><label>Token 预算<input type="number" min="0" max="50000" value={tokenBudget} onChange={(event) => setTokenBudget(Number(event.target.value))} /></label><label className="switch-inline"><Switch label="递归扫描" checked={recursive} onChange={setRecursive} /><span>递归扫描</span></label><button onClick={() => { setEntries([...entries, { ...emptyEntry, id: null, comment: `条目 ${entries.length + 1}` }]); setSelected(entries.length); }}><Plus size={14} />新增条目</button><button className="primary" onClick={() => void saveBook()}><Save size={14} />保存世界书</button></div>
            <div className="world-filter-bar" style={{ display: 'flex', flexDirection: 'column', gap: 6, marginBottom: 8 }}>
              <div style={{ position: 'relative', display: 'flex', alignItems: 'center' }}>
                <span style={{ position: 'absolute', left: 10, opacity: 0.6, pointerEvents: 'none', display: 'inline-flex' }}><Search size={14} /></span>
                <input value={worldSearch} onChange={(e) => setWorldSearch(e.target.value)} placeholder="搜索备注、关键词或正文…" style={{ width: '100%', paddingLeft: 30 }} />
              </div>
              <Segmented compact value={worldFilter} onChange={(v) => setWorldFilter(v as WorldEntryFilter)} ariaLabel="条目筛选" options={[
                { value: 'all', label: `全部 (${entries.length})` },
                { value: 'constant', label: '常驻' },
                { value: 'keyword', label: '关键词' },
                { value: 'disabled', label: '已禁用' },
              ]} />
            </div>
            <div className="world-list">{filteredEntries.map(({ entry: item, index }) => <button key={`${item.id}-${index}`} className={index === selected ? 'active' : ''} style={item.enabled ? undefined : { opacity: 0.55 }} onClick={() => setSelected(index)}><StatusLight iconOnly light={!item.enabled ? 'off' : item.constant ? 'blue' : 'green'} /><strong>{item.comment || `条目 ${index + 1}`}</strong><small>{!item.enabled ? '已禁用' : item.constant ? '常驻' : item.keys.join(', ') || '无关键词'}</small></button>)}</div>
            <div className="world-binding">
              <div className="panel-heading"><span>世界书绑定</span><span>{bookBinding.additional.length} 本附加</span></div>
              <p className="muted small">主世界书：<strong>{primaryName(bookBinding, card)}</strong>（默认取卡内置世界书名，空时用卡名）</p>
              {worldbooks.length > 0 ? (
                <MultiSelect
                  variant="compact"
                  ariaLabel="附加世界书绑定"
                  values={worldbooks
                    .filter((book) => book.name === primaryName(bookBinding, card) || bookBinding.additional.includes(book.name))
                    .map((book) => book.name)}
                  options={worldbooks.map((book) => {
                    const primary = book.name === primaryName(bookBinding, card);
                    return {
                      value: book.name,
                      label: book.name,
                      description: `${book.entries} 条 · ${primary ? '主世界书' : '附加'}`,
                      disabled: primary,
                    };
                  })}
                  onChange={(_nextValues, bookName) => void toggleBinding(bookName)}
                />
              ) : (
                <p className="muted small">世界书库暂无独立世界书，可在侧栏打开世界书库创建。</p>
              )}
              {onOpenWorldbooks && <button className="secondary full" onClick={onOpenWorldbooks}><BookOpen size={14} />打开世界书库</button>}
            </div>
          </div>
          <div className="world-detail">{entry ? <>
            <WorldEntryFields entry={entry} onPatch={patchEntry} />
            <div style={{ display: 'flex', gap: 8, marginTop: 8 }}>
              <button className="secondary" onClick={() => { const res = duplicateWorldEntry(entries, selected); setEntries(res.entries); setSelected(res.nextIndex); }}><Copy size={14} />复制条目</button>
              <button className="danger-button" onClick={() => { setEntries(entries.filter((_, index) => index !== selected)); setSelected(Math.max(0, selected - 1)); }}><Trash2 size={14} />删除条目</button>
            </div>
          </> : <div className="empty-state"><BookOpen size={34} /><h3>世界书为空</h3></div>}</div>
        </div>}
        {tab === 'regex' && <div className="card-studio-scroll">
          <div className="settings-form">
            <h3>卡内正则脚本</h3>
            <p className="muted">对应 SillyTavern 的 <code>extensions.regex_scripts</code> 结构，保存在原始角色卡 JSON 中；发送规则作用于提示词，显示规则作用于楼层渲染。</p>
            <label>regex_scripts JSON<textarea className="code-input" rows={22} value={regexJson} onChange={(event) => setRegexJson(event.target.value)} spellCheck={false} /></label>
            <button className="primary" onClick={() => void saveRegex()}><Save size={15} />保存正则脚本</button>
          </div>
        </div>}
        {tab === 'advanced' && <div className="card-studio-scroll">
          <div className="settings-form">
            <h3>extensions</h3>
            <p className="muted">用于 depth_prompt、MVU 初始化、正则脚本、图片提示词等扩展字段。只修改 <code>data.extensions</code>，不会损坏 V1/V2/V3 根结构。</p>
            <label>扩展 JSON<textarea className="code-input" rows={24} value={advanced} onChange={(event) => setAdvanced(event.target.value)} spellCheck={false} /></label>
            <button className="primary" onClick={() => void saveAdvanced()}><Save size={15} />保存扩展</button>
          </div>
        </div>}
      </main>
    </section>
  </div>;
}

function CoverGalleryThumb({ item, onPick }: { item: DocumentSummary; onPick: () => void }) {
  const [source, setSource] = useState('');
  useEffect(() => { void api.imageData(item.id).then(setSource).catch(() => setSource('')); }, [item.id]);
  return <article onClick={onPick} style={{ cursor: 'pointer' }}>
    <div className="gallery-image">{source ? <img src={source} alt={item.name} loading="lazy" /> : <div className="gallery-placeholder"><Images size={22} /></div>}</div>
    <strong>{item.name}</strong>
  </article>;
}
