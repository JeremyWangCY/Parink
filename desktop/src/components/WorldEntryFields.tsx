import { useState } from 'react';
import type { WorldEntry } from '../types';
import { splitKeys } from '../lib/worldbook';
import { ChevronDown, ChevronRight } from './icons';
import { Segmented } from './Segmented';
import { Stepper } from './Stepper';
import { Switch } from './Switch';

interface Props {
  entry: WorldEntry;
  onPatch: (patch: Partial<WorldEntry>) => void;
}

/** 世界书条目字段（默认精简核心字段，低频高级参数收进可折叠「高级触发」区块）。 */
export function WorldEntryFields({ entry, onPatch }: Props) {
  const [showAdvanced, setShowAdvanced] = useState(false);

  const rawNumber = (key: string, fallback: number) => {
    const value = entry.raw?.extensions as Record<string, unknown> | undefined;
    const n = Number(value?.[key]);
    return Number.isFinite(n) ? n : fallback;
  };
  const patchExtension = (key: string, value: unknown) => {
    const raw = { ...(entry.raw ?? {}) } as Record<string, unknown>;
    const extensions = { ...((raw.extensions as Record<string, unknown>) ?? {}), [key]: value };
    raw.extensions = extensions;
    onPatch({ raw });
  };
  const placement = entry.position === 'before_char' || entry.position === 'after_char' ? entry.position : 'depth';
  const patchPlacement = (value: string) => {
    if (value !== 'depth') {
      onPatch({ position: value });
      return;
    }
    const raw = { ...(entry.raw ?? {}) } as Record<string, unknown>;
    const extensions = { ...((raw.extensions as Record<string, unknown>) ?? {}), position: 4 };
    raw.extensions = extensions;
    onPatch({ position: 'depth', raw });
  };

  const depthVal = rawNumber('depth', 4);
  const roleVal = rawNumber('role', 0);
  const probabilityVal = rawNumber('probability', 100);
  const stickyVal = rawNumber('sticky', 0);
  const cooldownVal = rawNumber('cooldown', 0);
  const delayVal = rawNumber('delay', 0);
  const scanDepthVal = rawNumber('scan_depth', 0);

  const advancedCount = [
    entry.secondaryKeys.length > 0,
    entry.selective,
    entry.insertionOrder !== 100,
    placement === 'depth' && depthVal !== 4,
    roleVal !== 0,
    probabilityVal !== 100,
    stickyVal > 0,
    cooldownVal > 0,
    delayVal > 0,
    scanDepthVal > 0,
  ].filter(Boolean).length;

  return <>
    <div className="entry-enable-bar">
      <label className="switch-inline"><Switch label="启用" checked={entry.enabled} onChange={(checked) => onPatch({ enabled: checked })} /><span>{entry.enabled ? '已启用' : '已禁用'}</span></label>
    </div>
    <div className="form-grid two">
      <label>备注名<input value={entry.comment} onChange={(event) => onPatch({ comment: event.target.value })} /></label>
      <label>触发方式
        <Segmented
          value={entry.constant ? 'constant' : 'keyword'}
          onChange={(value) => onPatch({ constant: value === 'constant' })}
          ariaLabel="触发方式"
          options={[
            { value: 'constant', label: <span className="seg-light seg-light-blue"><span className="light-dot" aria-hidden="true" />常驻</span> },
            { value: 'keyword', label: <span className="seg-light seg-light-green"><span className="light-dot" aria-hidden="true" />关键词</span> },
          ]}
        />
      </label>
    </div>
    {!entry.constant && (
      <label>主关键词（逗号分隔）<input value={entry.keys.join(', ')} onChange={(event) => onPatch({ keys: splitKeys(event.target.value) })} /></label>
    )}
    <label>位置
      <Segmented compact value={placement} onChange={patchPlacement} ariaLabel="位置" options={[
        { value: 'before_char', label: '角色前' },
        { value: 'after_char', label: '角色后' },
        { value: 'depth', label: '按深度' },
      ]} />
    </label>

    <div className="world-advanced-fold">
      <button
        type="button"
        className="world-advanced-toggle"
        aria-expanded={showAdvanced}
        onClick={() => setShowAdvanced((v) => !v)}
      >
        {showAdvanced ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
        <span>高级触发</span>
        {advancedCount > 0 && <span className="world-advanced-badge mono">{advancedCount}</span>}
      </button>
      {showAdvanced && (
        <div className="world-advanced-body">
          <div className="form-grid two">
            <label>插入顺序<Stepper value={entry.insertionOrder} step={10} ariaLabel="插入顺序" onChange={(value) => onPatch({ insertionOrder: value })} /></label>
            <label>角色<Segmented compact value={String(roleVal)} onChange={(val) => patchExtension('role', Number(val))} ariaLabel="角色" options={[
              { value: '0', label: 'system' },
              { value: '1', label: 'user' },
              { value: '2', label: 'assistant' },
            ]} /></label>
          </div>
          <div className="form-grid two">
            <label>次关键词（逗号分隔）<input value={entry.secondaryKeys.join(', ')} onChange={(event) => onPatch({ secondaryKeys: splitKeys(event.target.value) })} /></label>
            <div className="entry-switch-row" style={{ alignSelf: 'end', paddingBottom: 6 }}>
              <label className="switch-inline"><Switch label="需要次关键词" checked={entry.selective} onChange={(checked) => onPatch({ selective: checked })} /><span>需要次关键词</span></label>
            </div>
          </div>
          <div className="form-grid three">
            <label>深度<Stepper value={depthVal} min={0} max={20} unit="层" ariaLabel="深度" onChange={(value) => patchExtension('depth', value)} /></label>
            <label>概率<Stepper value={probabilityVal} min={0} max={100} step={5} unit="%" ariaLabel="概率" onChange={(value) => patchExtension('probability', value)} /></label>
            <label>扫描深度<Stepper value={scanDepthVal} min={0} max={50} unit="层" ariaLabel="扫描深度" onChange={(value) => patchExtension('scan_depth', value)} /></label>
          </div>
          <div className="form-grid three">
            <label>粘性<Stepper value={stickyVal} min={0} max={20} unit="轮" ariaLabel="粘性" onChange={(value) => patchExtension('sticky', value)} /></label>
            <label>冷却<Stepper value={cooldownVal} min={0} max={20} unit="轮" ariaLabel="冷却" onChange={(value) => patchExtension('cooldown', value)} /></label>
            <label>延迟<Stepper value={delayVal} min={0} max={20} unit="轮" ariaLabel="延迟" onChange={(value) => patchExtension('delay', value)} /></label>
          </div>
        </div>
      )}
    </div>

    <label>内容（支持 {'{{user}}'}、变量与 @@decorators）<textarea rows={14} value={entry.content} onChange={(event) => onPatch({ content: event.target.value })} /></label>
  </>;
}
