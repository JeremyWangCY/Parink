import { useEffect, useState } from 'react';
import { ArrowDown, ArrowUp, Plus, Save, ScrollText, Trash2 } from '../icons';
import type { Preset, PresetListEntry, Sampling } from '../../types';
import { Switch } from '../Switch';

export function PresetsPanel({
  presets,
  preset,
  presetName,
  onImport,
  onChoose,
  onToggle,
  onMove,
  onSampling,
  onRaw,
  onDelete,
}: {
  presets: PresetListEntry[];
  preset: Preset | null;
  presetName: string;
  onImport: () => void;
  onChoose: (name: string, activate: boolean) => void;
  onToggle: (identifier: string, enabled: boolean) => void;
  onMove: (identifier: string, delta: number) => void;
  onSampling: (sampling: Sampling) => void;
  onRaw: (raw: unknown) => Promise<void>;
  onDelete: (name: string) => void;
}) {
  const [sampling, setSampling] = useState<Sampling | null>(null);
  const [rawMode, setRawMode] = useState(false);
  const [raw, setRaw] = useState('{}');
  const [rawError, setRawError] = useState('');
  useEffect(() => {
    setSampling(preset?.sampling ?? null);
    setRaw(JSON.stringify(preset?.raw ?? {}, null, 2));
    setRawError('');
  }, [preset]);
  const updateSampling = (key: keyof Sampling, value: string) => {
    if (!sampling) return;
    setSampling({ ...sampling, [key]: value === '' ? null : Number(value) });
  };
  return (
    <section className="settings-section preset-workspace">
      {/* 空态自己带主操作，顶部不再重复放一个「导入预设」 */}
      {presets.length > 0 && (
        <div className="toolbar-row">
          <button onClick={onImport}><Plus size={15} />导入预设</button>
        </div>
      )}
      <div className="preset-layout">
        {presets.length === 0 ? (
          /* 空态铺满整块工作区：以前只在 260px 左栏放一个小框，右侧 900px 全空 */
          <div className="empty-state preset-empty">
            <ScrollText size={32} />
            <h3>暂无预设</h3>
            <p>导入一份预设后，可在这里逐条开关、排序与调整采样参数。</p>
            <button className="primary" onClick={onImport}><Plus size={15} />导入预设</button>
          </div>
        ) : (
          <>
            <aside className="preset-list">
              {presets.map((item) => (
                <article key={item.name} className={item.name === presetName ? 'active' : ''}>
                  <button className="preset-main" onClick={() => onChoose(item.name, true)}>
                    <span>{item.name}</span>
                    <small>{item.enabled}/{item.total} 条启用 · {new Date(item.updatedAt).toLocaleDateString()}</small>
                  </button>
                  <div className="tiny-actions">
                    <button onClick={() => onChoose(item.name, false)} aria-label="查看">查看</button>
                    <button onClick={() => onDelete(item.name)} aria-label="删除"><Trash2 size={13} /></button>
                  </div>
                </article>
              ))}
            </aside>
            <div className="preset-editor">
              {preset ? (
                <>
                <header className="editor-head">
                  <div>
                    <h3>{preset.name}</h3>
                    <p>{preset.prompts.length} 条 · {preset.prompts.filter((item) => item.enabled).length} 条启用</p>
                  </div>
                  <div className="tiny-actions">
                    <button onClick={() => setRawMode((value) => !value)}>{rawMode ? '结构化' : '原始 JSON'}</button>
                    <button onClick={() => onChoose(preset.name, true)}>设为当前</button>
                  </div>
                </header>
                {rawMode ? (
                  <div className="raw-preset">
                    <textarea
                      className="code-editor raw"
                      value={raw}
                      onChange={(event) => {
                        setRaw(event.target.value);
                        if (rawError) setRawError('');
                      }}
                      spellCheck={false}
                    />
                    {rawError && <p className="error-banner">{rawError}</p>}
                    <footer className="section-actions">
                      <button
                        className="primary"
                        onClick={() => {
                          try {
                            const parsed = JSON.parse(raw);
                            setRawError('');
                            void onRaw(parsed);
                          } catch {
                            setRawError('JSON 语法错误，未保存');
                          }
                        }}
                      >
                        <Save size={15} />保存原始预设
                      </button>
                    </footer>
                  </div>
                ) : (
                  <>
                    <div className="prompt-list">
                      {preset.prompts.map((item, index) => (
                        <article key={item.identifier} className={item.enabled ? 'enabled' : 'disabled'}>
                          <Switch
                            className="prompt-switch"
                            label={`启用 ${item.name || item.identifier}`}
                            checked={item.enabled}
                            onChange={(next) => onToggle(item.identifier, next)}
                          />
                          <div className="prompt-copy">
                            <strong>{item.name || item.identifier}</strong>
                            <small>{item.marker ? `marker · ${item.identifier}` : `position ${item.position} · depth ${item.depth} · order ${item.order}`}</small>
                          </div>
                          <div className="tiny-actions">
                            <button onClick={() => onMove(item.identifier, -1)} disabled={index === 0}><ArrowUp size={13} /></button>
                            <button onClick={() => onMove(item.identifier, 1)} disabled={index === preset.prompts.length - 1}><ArrowDown size={13} /></button>
                          </div>
                        </article>
                      ))}
                    </div>
                    {sampling && (
                      <div className="sampling-card">
                        <h4>采样参数</h4>
                        <div className="form-grid three">
                          {([
                            ['temperature', '温度'],
                            ['topP', 'Top P'],
                            ['topK', 'Top K'],
                            ['frequencyPenalty', '频率惩罚'],
                            ['presencePenalty', '存在惩罚'],
                            ['maxTokens', '最大输出'],
                          ] as const).map(([key, label]) => (
                            <label key={key}>
                              {label}
                              <input
                                type="number"
                                step={key === 'topK' || key === 'maxTokens' ? 1 : 0.01}
                                value={sampling[key] ?? ''}
                                placeholder="跟随模型"
                                onChange={(event) => updateSampling(key, event.target.value)}
                              />
                            </label>
                          ))}
                        </div>
                        <footer className="section-actions">
                          <button className="primary" onClick={() => onSampling(sampling)}><Save size={15} />保存采样</button>
                        </footer>
                      </div>
                    )}
                  </>
                )}
              </>
              ) : (
                <div className="empty-state"><ScrollText size={32} /><h3>未选择预设</h3></div>
              )}
            </div>
          </>
        )}
      </div>
    </section>
  );
}
