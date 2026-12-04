import { ChevronDown, ChevronLeft, ChevronRight, Download, ImageUp, Search, Wand2 } from '../icons';
import { Segmented } from '../Segmented';
import { Select } from '../Select';
import { StatusLight } from '../StatusLight';
import { Switch } from '../Switch';
import { WorldEntryFields } from '../WorldEntryFields';
import type {
  CardSettings,
  CharacterCard,
  HijackMode,
  ModelProfile,
  Person,
  StageModels,
  WorldEntry,
} from '../../types';
import {
  type CardStudioTab,
  DEFAULT_SUMMARY_EVERY,
  DEFAULT_WINDOW,
  DEFAULT_WORDS_MAX,
  DEFAULT_WORDS_MIN,
  stageModelKeys,
} from './shared';

export function CardStudioMobileView({
  card,
  mobilePage,
  onMobilePageChange,
  onClose,
  error,
  onClearError,
  settingsMessage,
  onClearSettingsMessage,
  settingsBusy,
  onSaveSettings,
  onSaveFields,
  onSaveBook,
  onSaveRegex,
  onSaveAdvanced,
  coverUrl,
  coverBusy,
  onExportCard,
  onPickLocalCover,
  actionMessage,
  personLabel,
  wordsLabel,
  settings,
  onChangeSettings,
  bookName,
  onBookNameChange,
  entries,
  onStepNum,
  wordsExpanded,
  onToggleWordsExpanded,
  onSetNumber,
  currentStyleValue,
  defaultStyleLabel,
  styleNames,
  stageModelSummary,
  onOpenWorkbench,
  activeModelShort,
  profiles,
  onSetStageModel,
  fields,
  onChangeFields,
  worldSearch,
  onWorldSearchChange,
  filteredEntries,
  onSelectedChange,
  entry,
  onPatchEntry,
  regexJson,
  onRegexJsonChange,
  advanced,
  onAdvancedChange,
}: {
  card: CharacterCard;
  mobilePage: 'root' | CardStudioTab | 'models';
  onMobilePageChange: (page: 'root' | CardStudioTab | 'models') => void;
  onClose: () => void;
  error: string;
  onClearError: () => void;
  settingsMessage: string;
  onClearSettingsMessage: () => void;
  settingsBusy: boolean;
  onSaveSettings: () => void;
  onSaveFields: () => void;
  onSaveBook: () => void;
  onSaveRegex: () => void;
  onSaveAdvanced: () => void;
  coverUrl: string | null;
  coverBusy: boolean;
  onExportCard: () => void;
  onPickLocalCover: () => void;
  actionMessage: string;
  personLabel: string;
  wordsLabel: string;
  settings: CardSettings;
  onChangeSettings: (next: CardSettings) => void;
  bookName: string;
  onBookNameChange: (value: string) => void;
  entries: WorldEntry[];
  onStepNum: (key: 'window' | 'summaryEvery', delta: number, fallback: number, min: number, max: number) => void;
  wordsExpanded: boolean;
  onToggleWordsExpanded: () => void;
  onSetNumber: (key: 'window' | 'wordsMin' | 'wordsMax' | 'summaryEvery', raw: string) => void;
  currentStyleValue: string;
  defaultStyleLabel: string;
  styleNames: string[];
  stageModelSummary: string;
  onOpenWorkbench?: () => void;
  activeModelShort: string;
  profiles: ModelProfile[];
  onSetStageModel: (stage: keyof StageModels, value: string) => void;
  fields: Record<string, string>;
  onChangeFields: (next: Record<string, string>) => void;
  worldSearch: string;
  onWorldSearchChange: (value: string) => void;
  filteredEntries: Array<{ entry: WorldEntry; index: number }>;
  onSelectedChange: (index: number) => void;
  entry: WorldEntry | null;
  onPatchEntry: (patch: Partial<WorldEntry>) => void;
  regexJson: string;
  onRegexJsonChange: (value: string) => void;
  advanced: string;
  onAdvancedChange: (value: string) => void;
}) {
  const pageTitle =
    mobilePage === 'root'
      ? card.name
      : mobilePage === 'settings'
        ? '卡级设置'
        : mobilePage === 'models'
          ? '分阶段模型'
          : mobilePage === 'profile'
            ? '基础信息'
            : mobilePage === 'world'
              ? '世界书'
              : mobilePage === 'regex'
                ? '正则 / 脚本'
                : '高级 JSON';

  const onBack = () => {
    if (mobilePage === 'models') {
      onMobilePageChange('settings');
      return;
    }
    if (mobilePage !== 'root') {
      onMobilePageChange('root');
      return;
    }
    onClose();
  };

  return (
    <div className="mobile-push-page" role="dialog" aria-modal="true" aria-label="角色卡编辑">
      <header className="mobile-appbar">
        <button type="button" className="icon-button" aria-label="返回" onClick={onBack}>
          <ChevronLeft size={20} />
        </button>
        <h2>{pageTitle}</h2>
        <div className="mobile-appbar-actions">
          {(mobilePage === 'settings' || mobilePage === 'models') && (
            <button type="button" className="text-button mobile-save-btn" disabled={settingsBusy} onClick={onSaveSettings}>
              {settingsBusy ? '保存中…' : '保存'}
            </button>
          )}
          {mobilePage === 'profile' && (
            <button type="button" className="text-button mobile-save-btn" onClick={onSaveFields}>
              保存
            </button>
          )}
          {mobilePage === 'world' && (
            <button type="button" className="text-button mobile-save-btn" onClick={onSaveBook}>
              保存
            </button>
          )}
          {mobilePage === 'regex' && (
            <button type="button" className="text-button mobile-save-btn" onClick={onSaveRegex}>
              保存
            </button>
          )}
          {mobilePage === 'advanced' && (
            <button type="button" className="text-button mobile-save-btn" onClick={onSaveAdvanced}>
              保存
            </button>
          )}
        </div>
      </header>

      {error && (
        <p className="error-banner">
          {error}
          <button onClick={onClearError}>×</button>
        </p>
      )}
      {settingsMessage && (
        <p className="error-banner">
          {settingsMessage}
          <button onClick={onClearSettingsMessage}>×</button>
        </p>
      )}

      {mobilePage === 'root' && (
        <div className="mobile-push-body">
          <div className="mobile-card-hero">
            <span className="card-avatar" style={{ width: 50, height: 62, flex: '0 0 auto' }}>
              {coverUrl ? <img src={coverUrl} alt="卡封面" /> : card.name.slice(0, 1)}
            </span>
            <div className="mobile-card-hero-info">
              <strong>{card.name}</strong>
              <small>
                {card.creator || '未知作者'} · {card.spec.toUpperCase()}
              </small>
              <div className="mobile-card-hero-actions">
                <button type="button" className="secondary" onClick={onExportCard}>
                  <Download size={13} />
                  导出 JSON
                </button>
                <button type="button" className="secondary" disabled={coverBusy} onClick={onPickLocalCover}>
                  <ImageUp size={13} />
                  换封面
                </button>
              </div>
            </div>
          </div>
          {actionMessage && (
            <p className="key-import-note" style={{ margin: '0 16px 8px' }}>
              {actionMessage}
            </p>
          )}

          <div className="k-group">
            <button type="button" className="k-row" onClick={() => onMobilePageChange('settings')}>
              <span className="k-row-left">
                <span className="k-row-title">卡级设置</span>
                <span className="k-row-sub">
                  {personLabel} · {wordsLabel} · {settings.autoIllustrate ? '插画开' : '插画关'}
                </span>
              </span>
              <span className="k-row-right">
                <ChevronRight size={16} />
              </span>
            </button>
            <button type="button" className="k-row" onClick={() => onMobilePageChange('profile')}>
              <span className="k-row-left">
                <span className="k-row-title">档案与开场白</span>
                <span className="k-row-sub">描述、性格、开场白与提示词</span>
              </span>
              <span className="k-row-right">
                <ChevronRight size={16} />
              </span>
            </button>
            <button type="button" className="k-row" onClick={() => onMobilePageChange('world')}>
              <span className="k-row-left">
                <span className="k-row-title">世界书</span>
                <span className="k-row-sub">{bookName || '卡内世界书与附加挂载'}</span>
              </span>
              <span className="k-row-right">
                <span className="k-row-val">{entries.length} 条</span>
                <ChevronRight size={16} />
              </span>
            </button>
            <button type="button" className="k-row" onClick={() => onMobilePageChange('regex')}>
              <span className="k-row-left">
                <span className="k-row-title">正则 / 脚本</span>
              </span>
              <span className="k-row-right">
                <ChevronRight size={16} />
              </span>
            </button>
            <button type="button" className="k-row" onClick={() => onMobilePageChange('advanced')}>
              <span className="k-row-left">
                <span className="k-row-title">高级 JSON</span>
              </span>
              <span className="k-row-right">
                <ChevronRight size={16} />
              </span>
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
                <button
                  type="button"
                  aria-label="减少历史窗口"
                  onClick={() => onStepNum('window', -1, DEFAULT_WINDOW, 1, 200)}
                >
                  −
                </button>
                <span>{settings.window ?? DEFAULT_WINDOW} 层</span>
                <button
                  type="button"
                  aria-label="增加历史窗口"
                  onClick={() => onStepNum('window', 1, DEFAULT_WINDOW, 1, 200)}
                >
                  +
                </button>
              </div>
            </div>
            <div className="k-row">
              <span className="k-row-title">纪要周期</span>
              <div className="k-stepper">
                <button
                  type="button"
                  aria-label="减少纪要周期"
                  onClick={() => onStepNum('summaryEvery', -1, DEFAULT_SUMMARY_EVERY, 1, 100)}
                >
                  −
                </button>
                <span>{settings.summaryEvery ?? DEFAULT_SUMMARY_EVERY} 层</span>
                <button
                  type="button"
                  aria-label="增加纪要周期"
                  onClick={() => onStepNum('summaryEvery', 1, DEFAULT_SUMMARY_EVERY, 1, 100)}
                >
                  +
                </button>
              </div>
            </div>
            <button type="button" className="k-row" aria-expanded={wordsExpanded} onClick={onToggleWordsExpanded}>
              <span className="k-row-title">篇幅范围</span>
              <span className="k-row-right">
                <span className="k-row-val">{wordsLabel}</span>
                {wordsExpanded ? <ChevronDown size={16} /> : <ChevronRight size={16} />}
              </span>
            </button>
            {wordsExpanded && (
              <div className="k-inline-expand">
                <div className="range-pair">
                  <input
                    type="number"
                    min="0"
                    max="20000"
                    placeholder={String(DEFAULT_WORDS_MIN)}
                    aria-label="篇幅下限"
                    value={settings.wordsMin ?? ''}
                    onChange={(event) => onSetNumber('wordsMin', event.target.value)}
                  />
                  <span>—</span>
                  <input
                    type="number"
                    min="0"
                    max="20000"
                    placeholder={String(DEFAULT_WORDS_MAX)}
                    aria-label="篇幅上限"
                    value={settings.wordsMax ?? ''}
                    onChange={(event) => onSetNumber('wordsMax', event.target.value)}
                  />
                </div>
              </div>
            )}
            <div className="k-row">
              <span className="k-row-title">叙述人称</span>
              <Segmented
                value={settings.person === 'first' ? 'first' : 'third'}
                ariaLabel="叙述人称"
                onChange={(val) => onChangeSettings({ ...settings, person: val as Person })}
                options={[
                  { value: 'first', label: '第一人称' },
                  { value: 'third', label: '第三人称' },
                ]}
              />
            </div>
            <div className="k-row">
              <span className="k-row-title">AI 抢话</span>
              <Segmented
                value={settings.hijack ?? 'forbid'}
                ariaLabel="AI 抢话"
                onChange={(val) =>
                  onChangeSettings({ ...settings, hijack: (val === 'forbid' ? null : val) as HijackMode | null })
                }
                options={[
                  { value: 'forbid', label: '不抢话' },
                  { value: 'allow', label: '允许抢话' },
                ]}
              />
            </div>
            <div className="k-row">
              <span className="k-row-title">转述输入</span>
              <Segmented
                value={settings.paraphrase ?? 'forbid'}
                ariaLabel="转述输入"
                onChange={(val) =>
                  onChangeSettings({ ...settings, paraphrase: (val === 'forbid' ? null : val) as HijackMode | null })
                }
                options={[
                  { value: 'forbid', label: '不转述' },
                  { value: 'allow', label: '允许转述' },
                ]}
              />
            </div>
          </div>

          <div className="k-group">
            <label className="k-row">
              <span className="k-row-title">卡/预设选项</span>
              <Switch
                label="卡/预设选项"
                checked={settings.proseOptions === true}
                onChange={(checked) => onChangeSettings({ ...settings, proseOptions: checked })}
              />
            </label>
            <label className="k-row">
              <span className="k-row-title">表格选项</span>
              <Switch
                label="表格选项"
                checked={settings.options !== false}
                onChange={(checked) => onChangeSettings({ ...settings, options: checked })}
              />
            </label>
            <label className="k-row">
              <span className="k-row-title">检定</span>
              <Switch
                label="检定"
                checked={settings.checks === true}
                onChange={(checked) => onChangeSettings({ ...settings, checks: checked })}
              />
            </label>
            <label className="k-row">
              <span className="k-row-title">插画</span>
              <Switch
                label="插画"
                checked={settings.autoIllustrate === true}
                onChange={(checked) => onChangeSettings({ ...settings, autoIllustrate: checked })}
              />
            </label>
            {settings.autoIllustrate === true && (
              <div className="k-row">
                <span className="k-row-title">插图预设</span>
                <div style={{ minWidth: 168 }}>
                  <Select
                    ariaLabel="插图预设"
                    value={currentStyleValue}
                    onChange={(val) => onChangeSettings({ ...settings, imageStyle: val === '' ? null : val })}
                    options={[
                      { value: '', label: defaultStyleLabel },
                      ...styleNames.map((name) => ({ value: name, label: name })),
                    ]}
                  />
                </div>
              </div>
            )}
          </div>

          <div className="k-group">
            <button type="button" className="k-row" onClick={() => onMobilePageChange('models')}>
              <span className="k-row-title">分阶段模型</span>
              <span className="k-row-right">
                <span className="k-row-val">{stageModelSummary}</span>
                <ChevronRight size={16} />
              </span>
            </button>
            {onOpenWorkbench && (
              <button type="button" className="k-row" onClick={onOpenWorkbench}>
                <span className="k-row-title" style={{ display: 'inline-flex', alignItems: 'center', gap: 8 }}>
                  <Wand2 size={15} />
                  工作台改造
                </span>
                <span className="k-row-right">
                  <ChevronRight size={16} />
                </span>
              </button>
            )}
          </div>
        </div>
      )}

      {mobilePage === 'models' && (
        <div className="mobile-push-body mobile-form-pad">
          <div className="settings-form">
            {stageModelKeys.map(({ key, label }) => (
              <label key={key}>
                {label}阶段模型
                <Select
                  value={settings.stageModels?.[key] ?? ''}
                  ariaLabel={`${label}阶段模型`}
                  onChange={(val) => onSetStageModel(key, val)}
                  options={[
                    { value: '', label: `当前模型（${activeModelShort}）` },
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
      )}

      {mobilePage === 'profile' && (
        <div className="mobile-push-body mobile-form-pad">
          <div className="settings-form">
            <label>
              名字
              <input value={fields.name ?? ''} onChange={(event) => onChangeFields({ ...fields, name: event.target.value })} />
            </label>
            <label>
              作者
              <input
                value={fields.creator ?? ''}
                onChange={(event) => onChangeFields({ ...fields, creator: event.target.value })}
              />
            </label>
            <label>
              描述 / 设定
              <textarea
                rows={8}
                value={fields.description ?? ''}
                onChange={(event) => onChangeFields({ ...fields, description: event.target.value })}
              />
            </label>
            <label>
              性格
              <textarea
                rows={4}
                value={fields.personality ?? ''}
                onChange={(event) => onChangeFields({ ...fields, personality: event.target.value })}
              />
            </label>
            <label>
              场景
              <textarea
                rows={4}
                value={fields.scenario ?? ''}
                onChange={(event) => onChangeFields({ ...fields, scenario: event.target.value })}
              />
            </label>
            <label>
              主开场白
              <textarea
                rows={6}
                value={fields.firstMes ?? ''}
                onChange={(event) => onChangeFields({ ...fields, firstMes: event.target.value })}
              />
            </label>
            <label>
              系统提示词 / main
              <textarea
                rows={4}
                value={fields.systemPrompt ?? ''}
                onChange={(event) => onChangeFields({ ...fields, systemPrompt: event.target.value })}
              />
            </label>
          </div>
        </div>
      )}

      {mobilePage === 'world' && (
        <div className="mobile-push-body mobile-form-pad">
          <div className="settings-form">
            <label>
              世界书名
              <input value={bookName} onChange={(event) => onBookNameChange(event.target.value)} />
            </label>
            <div className="world-search-row">
              <Search size={14} />
              <input value={worldSearch} onChange={(event) => onWorldSearchChange(event.target.value)} placeholder="搜索条目" />
            </div>
            <div className="k-group" style={{ margin: 0 }}>
              {filteredEntries.map(({ entry: item, index }) => (
                <button key={index} type="button" className="k-row" onClick={() => onSelectedChange(index)}>
                  <span className="k-row-left">
                    <span className="k-row-title">{item.comment || item.keys.join(', ') || `条目 ${index + 1}`}</span>
                    <span className="k-row-sub">{item.keys.slice(0, 3).join(' · ') || '常驻 / 无关键词'}</span>
                  </span>
                  <StatusLight iconOnly light={!item.enabled ? 'off' : item.constant ? 'blue' : 'green'} />
                </button>
              ))}
            </div>
            {entry && <WorldEntryFields entry={entry} onPatch={onPatchEntry} />}
          </div>
        </div>
      )}

      {mobilePage === 'regex' && (
        <div className="mobile-push-body mobile-form-pad">
          <div className="settings-form">
            <textarea
              className="mono-editor"
              rows={16}
              value={regexJson}
              onChange={(event) => onRegexJsonChange(event.target.value)}
            />
          </div>
        </div>
      )}

      {mobilePage === 'advanced' && (
        <div className="mobile-push-body mobile-form-pad">
          <div className="settings-form">
            <textarea
              className="mono-editor"
              rows={16}
              value={advanced}
              onChange={(event) => onAdvancedChange(event.target.value)}
            />
          </div>
        </div>
      )}
    </div>
  );
}
