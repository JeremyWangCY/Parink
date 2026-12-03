import { useEffect, useMemo, useState } from 'react';
import { BookOpen, Braces, Code2, SlidersHorizontal, UserRound, X } from './icons';
import { pickFile, saveDialog } from '../lib/fileDialog';
import { api } from '../lib/api';
import { useMobile } from '../lib/useMobile';
import { useBackHandler, useEscapeKey } from '../lib/backStack';
import { filterWorldEntries, parseBinding, toggleAdditional, type WorldEntryFilter } from '../lib/worldbook';
import type {
  CardSettings,
  CardSummary,
  CharacterCard,
  DocumentSummary,
  ModelProfile,
  StageModels,
  StageSkills,
  WorldEntry,
  WorldbookBinding,
  WorldbookSummary,
  WritingSkill,
} from '../types';
import { CardProfileTab } from './cardStudio/CardProfileTab';
import { CardAdvancedTab, CardRegexTab } from './cardStudio/CardRegexAdvancedTab';
import { CardSettingsTab } from './cardStudio/CardSettingsTab';
import { CardStudioMobileView } from './cardStudio/CardStudioMobileView';
import { CardWorldTab } from './cardStudio/CardWorldTab';
import {
  builtinStyleNames,
  type CardStudioTab,
  DEFAULT_WORDS_MAX,
  DEFAULT_WORDS_MIN,
  diffSettings,
  emptySettings,
  normalizeCardSettings,
  stageModelKeys,
} from './cardStudio/shared';

interface Props {
  open: boolean;
  cardId: string | null;
  defaultProfileId?: string;
  onClose: () => void;
  onChanged: (summary: CardSummary) => void;
  onReload: () => Promise<void>;
  notify: (message: string) => void;
  onOpenWorldbooks?: () => void;
  onOpenWorkbench?: () => void;
}

export function CardStudio({ open, cardId, defaultProfileId, onClose, onChanged, onReload, notify, onOpenWorldbooks, onOpenWorkbench }: Props) {
  const isMobile = useMobile();
  const [card, setCard] = useState<CharacterCard | null>(null);
  const [tab, setTab] = useState<CardStudioTab>('profile');
  const [mobilePage, setMobilePage] = useState<'root' | CardStudioTab | 'models'>('root');
  const [wordsExpanded, setWordsExpanded] = useState(false);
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
  const [profiles, setProfiles] = useState<ModelProfile[]>([]);
  const [writingCatalog, setWritingCatalog] = useState<WritingSkill[]>([]);
  const [writingEnabled, setWritingEnabled] = useState<string[]>([]);
  const [styleNames, setStyleNames] = useState<string[]>(builtinStyleNames);
  const [globalStyleName, setGlobalStyleName] = useState<string>('');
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

  const handleBack = () => {
    if (isMobile) {
      if (mobilePage === 'models') { setMobilePage('settings'); return; }
      if (mobilePage !== 'root') { setMobilePage('root'); return; }
    }
    onClose();
  };
  useBackHandler(open, handleBack);
  useEscapeKey(open, handleBack);

  useEffect(() => {
    if (!open || !cardId) return;
    setError(''); setTab('profile'); setMobilePage('root'); setWordsExpanded(false); setActionMessage(''); setSettingsMessage('');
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
      setSettings(normalizeCardSettings(next));
    }).catch((reason) => setSettingsMessage(`读取卡级设置失败：${String(reason)}`));
    if (typeof api.listWritingSkills === 'function') {
      void api.listWritingSkills().then((res) => {
        setWritingCatalog(res.catalog ?? []);
        setWritingEnabled(res.enabled ?? []);
      }).catch(() => { setWritingCatalog([]); setWritingEnabled([]); });
    }
    if (typeof api.listImageStyles === 'function') {
      void api.listImageStyles().then((presets) => {
        const merged = Array.from(new Set([
          ...presets.map((p) => p.name).filter((n) => Boolean(n) && n !== '默认'),
          ...builtinStyleNames,
        ]));
        setStyleNames(merged);
      }).catch(() => setStyleNames(builtinStyleNames));
    }
    if (typeof api.settingsBundle === 'function') {
      void api.settingsBundle().then((bundle) => {
        const active = (bundle.active_style ?? '').trim();
        setGlobalStyleName(active && active !== '默认' ? active : '');
      }).catch(() => setGlobalStyleName(''));
    }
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
        setSettings(normalizeCardSettings(reread));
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

  const switchTab = (next: CardStudioTab) => { setTab(next); setNavOpen(false); };

  const wordsLabel = `${settings.wordsMin ?? DEFAULT_WORDS_MIN}–${settings.wordsMax ?? DEFAULT_WORDS_MAX} 字`;
  const resolvedDefaultStyle = globalStyleName || styleNames[0] || '日系插画';
  const defaultStyleLabel = `默认（${resolvedDefaultStyle}）`;
  const currentStyleValue = settings.imageStyle && settings.imageStyle !== '默认' ? settings.imageStyle : '';
  const personLabel = settings.person === 'first' ? '第一人称' : '第三人称';
  const activeProfile = profiles.find((p) => p.id === defaultProfileId) ?? profiles[0] ?? null;
  const activeModelShort = activeProfile ? (activeProfile.model || activeProfile.name) : '未配置模型';
  const stageOverrideCount = stageModelKeys.filter(({ key }) => Boolean(settings.stageModels?.[key])).length;
  const stageModelSummary = stageOverrideCount > 0 ? `${activeModelShort} 等 ${stageOverrideCount + 1} 项` : activeModelShort;
  const stepNum = (key: 'window' | 'summaryEvery', delta: number, fallback: number, min: number, max: number) => {
    setSettings((current) => {
      const base = current[key] ?? fallback;
      const next = Math.max(min, Math.min(max, base + delta));
      return { ...current, [key]: next };
    });
  };

  if (isMobile) {
    return (
      <CardStudioMobileView
        card={card}
        mobilePage={mobilePage}
        onMobilePageChange={setMobilePage}
        onClose={onClose}
        error={error}
        onClearError={() => setError('')}
        settingsMessage={settingsMessage}
        onClearSettingsMessage={() => setSettingsMessage('')}
        settingsBusy={settingsBusy}
        onSaveSettings={() => void saveSettings()}
        onSaveFields={() => void saveFields()}
        onSaveBook={() => void saveBook()}
        onSaveRegex={() => void saveRegex()}
        onSaveAdvanced={() => void saveAdvanced()}
        coverUrl={coverUrl}
        coverBusy={coverBusy}
        onExportCard={() => void exportCardFile()}
        onPickLocalCover={() => void pickLocalCover()}
        actionMessage={actionMessage}
        personLabel={personLabel}
        wordsLabel={wordsLabel}
        settings={settings}
        onChangeSettings={setSettings}
        bookName={bookName}
        onBookNameChange={setBookName}
        entries={entries}
        onStepNum={stepNum}
        wordsExpanded={wordsExpanded}
        onToggleWordsExpanded={() => setWordsExpanded((v) => !v)}
        onSetNumber={setNumber}
        currentStyleValue={currentStyleValue}
        defaultStyleLabel={defaultStyleLabel}
        styleNames={styleNames}
        stageModelSummary={stageModelSummary}
        onOpenWorkbench={onOpenWorkbench}
        activeModelShort={activeModelShort}
        profiles={profiles}
        onSetStageModel={setStageModel}
        fields={fields}
        onChangeFields={setFields}
        worldSearch={worldSearch}
        onWorldSearchChange={setWorldSearch}
        filteredEntries={filteredEntries}
        onSelectedChange={setSelected}
        entry={entry}
        onPatchEntry={patchEntry}
        regexJson={regexJson}
        onRegexJsonChange={setRegexJson}
        advanced={advanced}
        onAdvancedChange={setAdvanced}
      />
    );
  }

  return (
    <div className="card-studio-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
      <section className="card-studio" role="dialog" aria-modal="true" aria-label="角色卡编辑">
        {navOpen && <div className="card-studio-nav-backdrop" onClick={() => setNavOpen(false)} />}
        <aside className={`card-studio-rail${navOpen ? ' open' : ''}`}>
          <header><h1>{card.name}</h1><p>{[card.creator, card.spec.toUpperCase()].filter(Boolean).join(' · ')}</p></header>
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
          {tab === 'profile' && <CardProfileTab fields={fields} onChangeFields={setFields} onSave={() => void saveFields()} />}
          {tab === 'settings' && (
            <CardSettingsTab
              card={card}
              coverUrl={coverUrl}
              coverBusy={coverBusy}
              actionMessage={actionMessage}
              galleryPickOpen={galleryPickOpen}
              galleryImages={galleryImages}
              onExportCard={() => void exportCardFile()}
              onPickLocalCover={() => void pickLocalCover()}
              onOpenGalleryPicker={() => void openGalleryPicker()}
              onPickGalleryCover={(id) => void pickGalleryCover(id)}
              settings={settings}
              onChangeSettings={setSettings}
              onSetNumber={setNumber}
              onSetStageModel={setStageModel}
              onSetStageSkillList={setStageSkillList}
              currentStyleValue={currentStyleValue}
              defaultStyleLabel={defaultStyleLabel}
              styleNames={styleNames}
              activeModelShort={activeModelShort}
              profiles={profiles}
              onOpenWorkbench={onOpenWorkbench}
              writingCatalog={writingCatalog}
              writingEnabled={writingEnabled}
              settingsBusy={settingsBusy}
              settingsMessage={settingsMessage}
              onSaveSettings={() => void saveSettings()}
              onClearSettingsMessage={() => setSettingsMessage('')}
            />
          )}
          {tab === 'world' && (
            <CardWorldTab
              card={card}
              bookName={bookName}
              onBookNameChange={setBookName}
              scanDepth={scanDepth}
              onScanDepthChange={setScanDepth}
              tokenBudget={tokenBudget}
              onTokenBudgetChange={setTokenBudget}
              recursive={recursive}
              onRecursiveChange={setRecursive}
              entries={entries}
              onEntriesChange={setEntries}
              selected={selected}
              onSelectedChange={setSelected}
              worldSearch={worldSearch}
              onWorldSearchChange={setWorldSearch}
              worldFilter={worldFilter}
              onWorldFilterChange={setWorldFilter}
              filteredEntries={filteredEntries}
              entry={entry}
              onPatchEntry={patchEntry}
              onSaveBook={() => void saveBook()}
              bookBinding={bookBinding}
              worldbooks={worldbooks}
              onToggleBinding={(name) => void toggleBinding(name)}
              onOpenWorldbooks={onOpenWorldbooks}
            />
          )}
          {tab === 'regex' && <CardRegexTab regexJson={regexJson} onChange={setRegexJson} onSave={() => void saveRegex()} />}
          {tab === 'advanced' && <CardAdvancedTab advanced={advanced} onChange={setAdvanced} onSave={() => void saveAdvanced()} />}
        </main>
      </section>
    </div>
  );
}
