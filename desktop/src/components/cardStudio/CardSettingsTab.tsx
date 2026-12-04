import { useEffect, useState } from 'react';
import { Download, ImageUp, Images, Save, Wand2 } from '../icons';
import { api } from '../../lib/api';
import { MultiSelect } from '../MultiSelect';
import { Segmented } from '../Segmented';
import { Select } from '../Select';
import { Switch } from '../Switch';
import type {
  CardSettings,
  CharacterCard,
  DocumentSummary,
  HijackMode,
  ModelProfile,
  Person,
  StageModels,
  StageSkills,
  WritingSkill,
} from '../../types';
import {
  DEFAULT_SUMMARY_EVERY,
  DEFAULT_WINDOW,
  DEFAULT_WORDS_MAX,
  DEFAULT_WORDS_MIN,
  stageModelKeys,
} from './shared';

function CoverGalleryThumb({ item, onPick }: { item: DocumentSummary; onPick: () => void }) {
  const [source, setSource] = useState('');
  useEffect(() => {
    void api.imageData(item.id).then(setSource).catch(() => setSource(''));
  }, [item.id]);
  return (
    <article onClick={onPick} style={{ cursor: 'pointer' }}>
      <div className="gallery-image">
        {source ? (
          <img src={source} alt={item.name} loading="lazy" />
        ) : (
          <div className="gallery-placeholder">
            <Images size={22} />
          </div>
        )}
      </div>
      <strong>{item.name}</strong>
    </article>
  );
}

export function CardSettingsTab({
  card,
  coverUrl,
  coverBusy,
  actionMessage,
  galleryPickOpen,
  galleryImages,
  onExportCard,
  onPickLocalCover,
  onOpenGalleryPicker,
  onPickGalleryCover,
  settings,
  onChangeSettings,
  onSetNumber,
  onSetStageModel,
  onSetStageSkillList,
  currentStyleValue,
  defaultStyleLabel,
  styleNames,
  activeModelShort,
  profiles,
  onOpenWorkbench,
  writingCatalog,
  writingEnabled,
  settingsBusy,
  settingsMessage,
  onSaveSettings,
  onClearSettingsMessage,
}: {
  card: CharacterCard;
  coverUrl: string | null;
  coverBusy: boolean;
  actionMessage: string;
  galleryPickOpen: boolean;
  galleryImages: DocumentSummary[];
  onExportCard: () => void;
  onPickLocalCover: () => void;
  onOpenGalleryPicker: () => void;
  onPickGalleryCover: (imageId: string) => void;
  settings: CardSettings;
  onChangeSettings: (next: CardSettings) => void;
  onSetNumber: (key: 'window' | 'wordsMin' | 'wordsMax' | 'summaryEvery', raw: string) => void;
  onSetStageModel: (stage: keyof StageModels, value: string) => void;
  onSetStageSkillList: (stage: keyof StageSkills, nextValues: string[] | null) => void;
  currentStyleValue: string;
  defaultStyleLabel: string;
  styleNames: string[];
  activeModelShort: string;
  profiles: ModelProfile[];
  onOpenWorkbench?: () => void;
  writingCatalog: WritingSkill[];
  writingEnabled: string[];
  settingsBusy: boolean;
  settingsMessage: string;
  onSaveSettings: () => void;
  onClearSettingsMessage: () => void;
}) {
  return (
    <div className="card-studio-scroll">
      <div className="settings-form">
        <div className="card-cover-strip">
          <span className="card-avatar" style={{ width: 48, height: 58, flex: '0 0 auto' }}>
            {coverUrl ? <img src={coverUrl} alt="卡封面" /> : card.name.slice(0, 1)}
          </span>
          <div className="card-cover-actions">
            <button className="secondary" onClick={onExportCard}>
              <Download size={14} />
              导出 JSON
            </button>
            <button className="secondary" disabled={coverBusy} onClick={onPickLocalCover}>
              <ImageUp size={14} />
              更换封面
            </button>
            <button className="secondary" onClick={onOpenGalleryPicker}>
              <Images size={14} />
              图库选封面
            </button>
          </div>
        </div>
        {actionMessage && <p className="key-import-note">{actionMessage}</p>}
        {galleryPickOpen && (
          <>
            {galleryImages.length === 0 ? (
              <p className="muted">图库暂无独立生成图。</p>
            ) : (
              <div className="gallery-grid">
                {galleryImages.map((item) => (
                  <CoverGalleryThumb key={item.id} item={item} onPick={() => onPickGalleryCover(item.id)} />
                ))}
              </div>
            )}
          </>
        )}
        <h3>卡级生成设置</h3>
        <div className="form-grid two">
          <label>
            历史窗口（最近 N 层）
            <input
              type="number"
              min="1"
              max="200"
              placeholder={String(DEFAULT_WINDOW)}
              value={settings.window ?? ''}
              onChange={(event) => onSetNumber('window', event.target.value)}
            />
          </label>
          <label>
            纪要周期（层）
            <input
              type="number"
              min="1"
              max="100"
              placeholder={String(DEFAULT_SUMMARY_EVERY)}
              value={settings.summaryEvery ?? ''}
              onChange={(event) => onSetNumber('summaryEvery', event.target.value)}
            />
          </label>
          <label className="sheet-field-full">
            篇幅范围（字符）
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
              <span>至</span>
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
          </label>
        </div>
        <label className="field-inline">
          <span>叙述人称</span>
          <Segmented
            value={settings.person === 'first' ? 'first' : 'third'}
            ariaLabel="叙述人称"
            onChange={(val) => onChangeSettings({ ...settings, person: val as Person })}
            options={[
              { value: 'first', label: '第一人称' },
              { value: 'third', label: '第三人称' },
            ]}
          />
        </label>
        <label className="field-inline">
          <span>AI 抢话</span>
          <Segmented
            value={settings.hijack ?? 'forbid'}
            ariaLabel="AI 抢话"
            onChange={(val) => onChangeSettings({ ...settings, hijack: (val === 'forbid' ? null : val) as HijackMode | null })}
            options={[
              { value: 'forbid', label: '不抢话' },
              { value: 'allow', label: '允许抢话' },
            ]}
          />
        </label>
        <label className="field-inline">
          <span>转述输入</span>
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
        </label>
        <div className="settings-subhead">功能开关</div>
        <label className="switch-row">
          <strong>卡/预设选项</strong>
          <Switch
            label="卡/预设选项"
            checked={settings.proseOptions === true}
            onChange={(checked) => onChangeSettings({ ...settings, proseOptions: checked })}
          />
        </label>
        <label className="switch-row">
          <strong>表格选项</strong>
          <Switch
            label="表格选项"
            checked={settings.options !== false}
            onChange={(checked) => onChangeSettings({ ...settings, options: checked })}
          />
        </label>
        <label className="switch-row">
          <strong>检定</strong>
          <Switch
            label="检定"
            checked={settings.checks === true}
            onChange={(checked) => onChangeSettings({ ...settings, checks: checked })}
          />
        </label>
        <label className="switch-row">
          <strong>插画</strong>
          <Switch
            label="插画"
            checked={settings.autoIllustrate === true}
            onChange={(checked) => onChangeSettings({ ...settings, autoIllustrate: checked })}
          />
        </label>
        {settings.autoIllustrate === true && (
          <label>
            插图预设
            <Select
              ariaLabel="插图预设"
              value={currentStyleValue}
              onChange={(val) => onChangeSettings({ ...settings, imageStyle: val === '' ? null : val })}
              options={[
                { value: '', label: defaultStyleLabel },
                ...styleNames.map((name) => ({ value: name, label: name })),
              ]}
            />
          </label>
        )}
        <details className="stage-model-details">
          <summary>分阶段模型{stageModelKeys.some(({ key }) => settings.stageModels?.[key]) ? ' · 已自定义' : ` · 全部使用${activeModelShort}`}</summary>
          <div className="form-grid two">
            {stageModelKeys.map(({ key, label }) => (
              <label key={key}>{label}阶段模型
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
        </details>
        {onOpenWorkbench && (
          <button type="button" className="secondary" onClick={onOpenWorkbench}>
            <Wand2 size={15} />
            打开工作台改造
          </button>
        )}
        {writingCatalog.length > 0 && (
          <>
            <h3>分阶段写作 Skill</h3>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              {stageModelKeys.map(({ key, label }) => {
                const override = settings.stageSkills?.[key];
                const effective =
                  override ??
                  writingEnabled.filter((name) => {
                    const found = writingCatalog.find((s) => s.name === name);
                    return (found?.stage || 'write') === key;
                  });
                return (
                  <div key={key} style={{ border: '1px solid var(--soft-line)', borderRadius: 8, padding: 10 }}>
                    <div className="panel-heading" style={{ marginBottom: 6 }}>
                      <span>
                        {label}阶段 Skill（
                        {override == null ? '跟随全局' : override.length === 0 ? '已关闭' : `已选 ${override.length} 条`}）
                      </span>
                      {override != null && (
                        <button type="button" className="text-button" onClick={() => onSetStageSkillList(key, null)}>
                          恢复跟随全局
                        </button>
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
                      onChange={(nextValues) => onSetStageSkillList(key, nextValues)}
                    />
                  </div>
                );
              })}
            </div>
          </>
        )}
        <button className="primary" disabled={settingsBusy} onClick={onSaveSettings}>
          <Save size={15} />
          {settingsBusy ? '保存中…' : '保存卡级设置'}
        </button>
        {settingsMessage && (
          <p className="error-banner">
            {settingsMessage}
            <button onClick={onClearSettingsMessage}>×</button>
          </p>
        )}
      </div>
    </div>
  );
}
