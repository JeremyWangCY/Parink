import type { WorldEntry } from '../types';
import { splitKeys } from '../lib/worldbook';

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
    <div className="form-grid two"><label>备注名<input value={entry.comment} onChange={(event) => onPatch({ comment: event.target.value })} /></label><label>插入顺序<input type="number" value={entry.insertionOrder} onChange={(event) => onPatch({ insertionOrder: Number(event.target.value) })} /></label></div>
    <label>主关键词（逗号分隔）<input value={entry.keys.join(', ')} onChange={(event) => onPatch({ keys: splitKeys(event.target.value) })} /></label>
    <label>次关键词（逗号分隔）<input value={entry.secondaryKeys.join(', ')} onChange={(event) => onPatch({ secondaryKeys: splitKeys(event.target.value) })} /></label>
    <div className="form-grid three"><label>位置<select value={placement} onChange={(event) => patchPlacement(event.target.value)}><option value="before_char">角色前</option><option value="after_char">角色后</option><option value="depth">按深度插入</option></select></label><label>深度<input type="number" min="0" max="20" value={rawNumber('depth', 4)} onChange={(event) => patchExtension('depth', Number(event.target.value))} /></label><label>角色<select value={rawNumber('role', 0)} onChange={(event) => patchExtension('role', Number(event.target.value))}><option value={0}>system</option><option value={1}>user</option><option value={2}>assistant</option></select></label></div>
    <div className="check-row"><label><input type="checkbox" checked={entry.enabled} onChange={(event) => onPatch({ enabled: event.target.checked })} />启用</label><label><input type="checkbox" checked={entry.constant} onChange={(event) => onPatch({ constant: event.target.checked })} />常驻</label><label><input type="checkbox" checked={entry.selective} onChange={(event) => onPatch({ selective: event.target.checked })} />需要次关键词</label><label><input type="checkbox" checked={Boolean((entry.raw?.extensions as Record<string, unknown> | undefined)?.ignore_budget)} onChange={(event) => patchExtension('ignore_budget', event.target.checked)} />忽略预算</label></div>
    <label>内容（支持 {'{{user}}'}、变量与 @@decorators）<textarea rows={16} value={entry.content} onChange={(event) => onPatch({ content: event.target.value })} /></label>
  </>;
}
