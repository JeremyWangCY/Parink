import { useMemo, useState } from 'react';
import { Plus, RotateCcw, Search, X } from './icons';
import { parseVariablesJson, pathKey, setVariableAtPath, valueAtPath, type VarLeaf } from '../lib/mvuEditor';
import { Segmented } from './Segmented';
import { Stepper } from './Stepper';
import { Switch } from './Switch';
import { uia, UIA_IDS } from '../lib/uia';
import { isSubmitEnter } from '../lib/ime';

interface Props {
  value: string;
  baseline: string;
  onChange: (nextJson: string) => void;
}

/**
 * 结构化 MVU 变量卡片编辑器：
 * - 自动识别 `stat_data` 分组与 `[值, "说明"]` MVU 二元组，按数据类型分配 `Switch` / `Stepper` / 文本框 / 标签列表；
 * - 支持按变量名或值筛选、仅看已修改项、单字段一键还原；
 * - 右上角可随时切回「原始 JSON」以便粘贴或高级排错。
 */
export function VariableEditor({ value, baseline, onChange }: Props) {
  const [mode, setMode] = useState<'cards' | 'json'>('cards');
  const [query, setQuery] = useState('');
  const [onlyDirty, setOnlyDirty] = useState(false);

  const parsed = useMemo(() => parseVariablesJson(value), [value]);
  const baseParsed = useMemo(() => parseVariablesJson(baseline), [baseline]);

  const isLeafDirty = (leaf: VarLeaf) => {
    const orig = valueAtPath(baseParsed.root, leaf.path);
    return JSON.stringify(orig) !== JSON.stringify(leaf.value);
  };

  const dirtyCount = useMemo(
    () => parsed.groups.reduce((sum, g) => sum + g.items.filter(isLeafDirty).length, 0),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [parsed, baseParsed],
  );

  const needle = query.trim().toLowerCase();
  const visibleGroups = useMemo(() => {
    return parsed.groups
      .map((group) => ({
        ...group,
        items: group.items.filter((item) => {
          if (onlyDirty && !isLeafDirty(item)) return false;
          if (!needle) return true;
          return (
            item.key.toLowerCase().includes(needle)
            || group.name.toLowerCase().includes(needle)
            || (item.mvuDesc?.toLowerCase().includes(needle) ?? false)
            || String(item.value ?? '').toLowerCase().includes(needle)
          );
        }),
      }))
      .filter((group) => group.items.length > 0);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [parsed, baseParsed, needle, onlyDirty]);

  const patchLeaf = (leaf: VarLeaf, nextValue: unknown) => {
    try {
      const nextJson = setVariableAtPath(value, leaf.path, nextValue, leaf.isMvuTuple);
      onChange(nextJson);
    } catch {
      // ignore if raw JSON is temporarily malformed
    }
  };

  const resetLeaf = (leaf: VarLeaf) => {
    const orig = valueAtPath(baseParsed.root, leaf.path);
    if (orig !== undefined) patchLeaf(leaf, orig);
  };

  return (
    <div className="var-editor" {...uia(UIA_IDS.inspector.variables, '变量快照编辑器')}>
      <div className="var-editor-toolbar">
        <Segmented
          compact
          ariaLabel="变量编辑模式"
          value={parsed.ok ? mode : 'json'}
          onChange={(v) => setMode(v as 'cards' | 'json')}
          options={[
            { value: 'cards', label: `单项编辑 (${parsed.totalCount})` },
            { value: 'json', label: '原始 JSON' },
          ]}
        />
        {dirtyCount > 0 && mode === 'cards' && (
          <button
            type="button"
            className={`choice-chip${onlyDirty ? ' active' : ''}`}
            onClick={() => setOnlyDirty((v) => !v)}
          >
            已改 {dirtyCount}
          </button>
        )}
      </div>

      {(!parsed.ok || mode === 'json') ? (
        <>
          {!parsed.ok && <p className="muted small">当前文本不是合法 JSON，已切回源码编辑以便修正。</p>}
          <textarea
            className="code-editor"
            value={value}
            onChange={(event) => onChange(event.target.value)}
            spellCheck={false}
          />
        </>
      ) : parsed.totalCount === 0 ? (
        <div className="sheet-empty-card">当前楼层暂无 MVU 变量；可点击下方「按 MVU 规则二次结算」或切到原始 JSON 手动写入。</div>
      ) : (
        <>
          <div className="var-search-box">
            <Search size={13} />
            <input
              value={query}
              onChange={(event) => setQuery(event.target.value)}
              placeholder="筛选变量名、分组或值…"
            />
            {query && (
              <button type="button" className="icon-button" aria-label="清空筛选" onClick={() => setQuery('')}>
                <X size={12} />
              </button>
            )}
          </div>

          <div className="var-group-list">
            {visibleGroups.length === 0 ? (
              <div className="sheet-empty-card">没有匹配的变量</div>
            ) : visibleGroups.map((group) => (
              <details key={group.name} className="var-group-card" open>
                <summary className="var-group-head">
                  <strong>{group.name}</strong>
                  <span className="sheet-row-id">{group.items.length}</span>
                </summary>
                <div className="var-group-body">
                  {group.items.map((leaf) => {
                    const dirty = isLeafDirty(leaf);
                    return (
                      <div key={pathKey(leaf.path)} className={`var-item${dirty ? ' is-dirty' : ''}`}>
                        <div className="var-item-head">
                          <span className="var-item-name">
                            {dirty && <span className="var-dirty-dot" title="已修改未保存" />}
                            {leaf.key}
                          </span>
                          {dirty && (
                            <button
                              type="button"
                              className="var-reset-btn"
                              title="还原此项"
                              onClick={() => resetLeaf(leaf)}
                            >
                              <RotateCcw size={12} />
                            </button>
                          )}
                        </div>
                        {leaf.mvuDesc && <small className="var-item-desc">{leaf.mvuDesc}</small>}
                        <VarValueControl leaf={leaf} onChange={(next) => patchLeaf(leaf, next)} />
                      </div>
                    );
                  })}
                </div>
              </details>
            ))}
          </div>
        </>
      )}
    </div>
  );
}

function VarValueControl({ leaf, onChange }: { leaf: VarLeaf; onChange: (next: unknown) => void }) {
  const [newTag, setNewTag] = useState('');
  const val = leaf.value;

  if (typeof val === 'boolean') {
    return (
      <div className="var-switch-line">
        <span className="muted small">{val ? '已开启 (true)' : '已关闭 (false)'}</span>
        <Switch label={leaf.key} checked={val} onChange={(checked) => onChange(checked)} />
      </div>
    );
  }

  if (typeof val === 'number') {
    const step = Number.isInteger(val) ? 1 : 0.1;
    return <Stepper value={val} step={step} ariaLabel={leaf.key} onChange={(next) => onChange(next)} />;
  }

  if (Array.isArray(val) && val.every((item) => typeof item === 'string' || typeof item === 'number')) {
    return (
      <div className="var-array-box">
        <div className="var-array-tags">
          {val.map((item, idx) => (
            <span key={`${idx}-${String(item)}`} className="var-tag">
              {String(item)}
              <button
                type="button"
                aria-label={`移除 ${String(item)}`}
                onClick={() => onChange(val.filter((_, i) => i !== idx))}
              >
                <X size={11} />
              </button>
            </span>
          ))}
        </div>
        <div className="var-array-add">
          <input
            value={newTag}
            placeholder="新增条目…"
            onChange={(event) => setNewTag(event.target.value)}
            onKeyDown={(event) => {
              if (isSubmitEnter(event) && newTag.trim()) {
                event.preventDefault();
                onChange([...val, newTag.trim()]);
                setNewTag('');
              }
            }}
          />
          <button
            type="button"
            className="tiny"
            disabled={!newTag.trim()}
            onClick={() => {
              if (!newTag.trim()) return;
              onChange([...val, newTag.trim()]);
              setNewTag('');
            }}
          >
            <Plus size={12} />
          </button>
        </div>
      </div>
    );
  }

  if (typeof val === 'string' || val === null || val === undefined) {
    const str = val == null ? '' : String(val);
    if (str.includes('\n') || str.length > 60) {
      return (
        <textarea
          rows={2}
          className="var-text-input"
          value={str}
          onChange={(event) => onChange(event.target.value)}
        />
      );
    }
    return (
      <input
        className="var-text-input"
        value={str}
        placeholder="—"
        onChange={(event) => onChange(event.target.value)}
      />
    );
  }

  // 复杂数组对象（如已完成怪谈列表）以紧凑 JSON 展示，可局部编辑
  return (
    <textarea
      rows={3}
      className="code-editor var-json-leaf"
      defaultValue={JSON.stringify(val, null, 2)}
      onBlur={(event) => {
        try {
          onChange(JSON.parse(event.target.value));
        } catch {
          // 保持合法值
        }
      }}
      spellCheck={false}
    />
  );
}
