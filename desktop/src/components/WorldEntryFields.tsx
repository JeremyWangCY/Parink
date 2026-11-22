import type { WorldEntry } from '../types';
import { splitKeys } from '../lib/worldbook';
import { Segmented } from './Segmented';
import { Stepper } from './Stepper';
import { Switch } from './Switch';

interface Props {
  entry: WorldEntry;
  onPatch: (patch: Partial<WorldEntry>) => void;
}

/** 世界书条目字段（与卡内置 character_book 编辑器共用，不引入第二套 schema）。 */
export function WorldEntryFields({ entry, onPatch }: Props) {
  const rawNumber = (key: string, fallback: number) => {
    const value = entry.raw?.extensions as Record<string, unknown> | undefined;
    return Number(value?.[key] ?? fallback);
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

  return <>
    <div className="entry-enable-bar">
      <label className="switch-inline"><Switch label="启用" checked={entry.enabled} onChange={(checked) => onPatch({ enabled: checked })} /><span>{entry.enabled ? '已启用' : '已禁用'}</span></label>
    </div>
    <div className="form-grid two"><label>备注名<input value={entry.comment} onChange={(event) => onPatch({ comment: event.target.value })} /></label><label>插入顺序<Stepper value={entry.insertionOrder} step={10} ariaLabel="插入顺序" onChange={(value) => onPatch({ insertionOrder: value })} /></label></div>
    <label>触发方式
      <Segmented
        value={entry.constant ? 'constant' : 'keyword'}
        onChange={(value) => onPatch({ constant: value === 'constant' })}
        ariaLabel="触发方式"
        options={[
          { value: 'constant', label: <span className="seg-light seg-light-blue"><span className="light-dot" aria-hidden="true" />蓝灯 · 常驻</span> },
          { value: 'keyword', label: <span className="seg-light seg-light-green"><span className="light-dot" aria-hidden="true" />绿灯 · 关键词</span> },
        ]}
      />
    </label>
    <label>主关键词（逗号分隔）<input value={entry.keys.join(', ')} onChange={(event) => onPatch({ keys: splitKeys(event.target.value) })} /></label>
    <label>次关键词（逗号分隔）<input value={entry.secondaryKeys.join(', ')} onChange={(event) => onPatch({ secondaryKeys: splitKeys(event.target.value) })} /></label>
    <div className="entry-switch-row">
      <label className="switch-inline"><Switch label="需要次关键词" checked={entry.selective} onChange={(checked) => onPatch({ selective: checked })} /><span>需要次关键词</span></label>
    </div>
    <div className="form-grid three">
      <label>位置<Segmented compact value={placement} onChange={patchPlacement} ariaLabel="位置" options={[
        { value: 'before_char', label: '角色前' },
        { value: 'after_char', label: '角色后' },
        { value: 'depth', label: '按深度' },
      ]} /></label>
      <label>深度<Stepper value={rawNumber('depth', 4)} min={0} max={20} unit="层" ariaLabel="深度" onChange={(value) => patchExtension('depth', value)} /></label>
      <label>角色<Segmented compact value={String(rawNumber('role', 0))} onChange={(val) => patchExtension('role', Number(val))} ariaLabel="角色" options={[
        { value: '0', label: 'system' },
        { value: '1', label: 'user' },
        { value: '2', label: 'assistant' },
      ]} /></label>
    </div>
    <label>内容（支持 {'{{user}}'}、变量与 @@decorators）<textarea rows={16} value={entry.content} onChange={(event) => onPatch({ content: event.target.value })} /></label>
  </>;
}
