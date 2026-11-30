import { BookOpen, Copy, Plus, Save, Search, Trash2 } from '../icons';
import { duplicateWorldEntry, primaryName, type WorldEntryFilter } from '../../lib/worldbook';
import type { CharacterCard, WorldEntry, WorldbookBinding, WorldbookSummary } from '../../types';
import { MultiSelect } from '../MultiSelect';
import { Segmented } from '../Segmented';
import { StatusLight } from '../StatusLight';
import { Switch } from '../Switch';
import { WorldEntryFields } from '../WorldEntryFields';
import { emptyEntry } from './shared';

export function CardWorldTab({
  card,
  bookName,
  onBookNameChange,
  scanDepth,
  onScanDepthChange,
  tokenBudget,
  onTokenBudgetChange,
  recursive,
  onRecursiveChange,
  entries,
  onEntriesChange,
  selected,
  onSelectedChange,
  worldSearch,
  onWorldSearchChange,
  worldFilter,
  onWorldFilterChange,
  filteredEntries,
  entry,
  onPatchEntry,
  onSaveBook,
  bookBinding,
  worldbooks,
  onToggleBinding,
  onOpenWorldbooks,
}: {
  card: CharacterCard;
  bookName: string;
  onBookNameChange: (value: string) => void;
  scanDepth: number;
  onScanDepthChange: (value: number) => void;
  tokenBudget: number;
  onTokenBudgetChange: (value: number) => void;
  recursive: boolean;
  onRecursiveChange: (value: boolean) => void;
  entries: WorldEntry[];
  onEntriesChange: (next: WorldEntry[]) => void;
  selected: number;
  onSelectedChange: (index: number) => void;
  worldSearch: string;
  onWorldSearchChange: (value: string) => void;
  worldFilter: WorldEntryFilter;
  onWorldFilterChange: (value: WorldEntryFilter) => void;
  filteredEntries: Array<{ entry: WorldEntry; index: number }>;
  entry: WorldEntry | null;
  onPatchEntry: (patch: Partial<WorldEntry>) => void;
  onSaveBook: () => void;
  bookBinding: WorldbookBinding;
  worldbooks: WorldbookSummary[];
  onToggleBinding: (name: string) => void;
  onOpenWorldbooks?: () => void;
}) {
  return (
    <div className="world-editor">
      <div className="card-studio-scroll">
        <div className="world-settings">
          <label>
            世界书名称
            <input value={bookName} onChange={(event) => onBookNameChange(event.target.value)} />
          </label>
          <label>
            扫描深度
            <input
              type="number"
              min="0"
              max="20"
              value={scanDepth}
              onChange={(event) => onScanDepthChange(Number(event.target.value))}
            />
          </label>
          <label>
            Token 预算
            <input
              type="number"
              min="0"
              max="50000"
              value={tokenBudget}
              onChange={(event) => onTokenBudgetChange(Number(event.target.value))}
            />
          </label>
          <label className="switch-inline">
            <Switch label="递归扫描" checked={recursive} onChange={onRecursiveChange} />
            <span>递归扫描</span>
          </label>
          <button
            onClick={() => {
              onEntriesChange([...entries, { ...emptyEntry, id: null, comment: `条目 ${entries.length + 1}` }]);
              onSelectedChange(entries.length);
            }}
          >
            <Plus size={14} />
            新增条目
          </button>
          <button className="primary" onClick={onSaveBook}>
            <Save size={14} />
            保存世界书
          </button>
        </div>
        <div className="world-filter-bar" style={{ display: 'flex', flexDirection: 'column', gap: 6, marginBottom: 8 }}>
          <div style={{ position: 'relative', display: 'flex', alignItems: 'center' }}>
            <span style={{ position: 'absolute', left: 10, opacity: 0.6, pointerEvents: 'none', display: 'inline-flex' }}>
              <Search size={14} />
            </span>
            <input
              value={worldSearch}
              onChange={(e) => onWorldSearchChange(e.target.value)}
              placeholder="搜索备注、关键词或正文…"
              style={{ width: '100%', paddingLeft: 30 }}
            />
          </div>
          <Segmented
            compact
            value={worldFilter}
            onChange={(v) => onWorldFilterChange(v as WorldEntryFilter)}
            ariaLabel="条目筛选"
            options={[
              { value: 'all', label: `全部 (${entries.length})` },
              { value: 'constant', label: '常驻' },
              { value: 'keyword', label: '关键词' },
              { value: 'disabled', label: '已禁用' },
            ]}
          />
        </div>
        <div className="world-list">
          {filteredEntries.map(({ entry: item, index }) => (
            <button
              key={`${item.id}-${index}`}
              className={index === selected ? 'active' : ''}
              style={item.enabled ? undefined : { opacity: 0.55 }}
              onClick={() => onSelectedChange(index)}
            >
              <StatusLight iconOnly light={!item.enabled ? 'off' : item.constant ? 'blue' : 'green'} />
              <strong>{item.comment || `条目 ${index + 1}`}</strong>
              <small>{!item.enabled ? '已禁用' : item.constant ? '常驻' : item.keys.join(', ') || '无关键词'}</small>
            </button>
          ))}
        </div>
        <div className="world-binding">
          <div className="panel-heading">
            <span>世界书绑定</span>
            <span>{bookBinding.additional.length} 本附加</span>
          </div>
          <p className="muted small">
            主世界书：<strong>{primaryName(bookBinding, card)}</strong>（默认取卡内置世界书名，空时用卡名）
          </p>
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
              onChange={(_nextValues, name) => onToggleBinding(name)}
            />
          ) : (
            <p className="muted small">世界书库暂无独立世界书，可在侧栏打开世界书库创建。</p>
          )}
          {onOpenWorldbooks && (
            <button className="secondary full" onClick={onOpenWorldbooks}>
              <BookOpen size={14} />
              打开世界书库
            </button>
          )}
        </div>
      </div>
      <div className="world-detail">
        {entry ? (
          <>
            <WorldEntryFields entry={entry} onPatch={onPatchEntry} />
            <div style={{ display: 'flex', gap: 8, marginTop: 8 }}>
              <button
                className="secondary"
                onClick={() => {
                  const res = duplicateWorldEntry(entries, selected);
                  onEntriesChange(res.entries);
                  onSelectedChange(res.nextIndex);
                }}
              >
                <Copy size={14} />
                复制条目
              </button>
              <button
                className="danger-button"
                onClick={() => {
                  onEntriesChange(entries.filter((_, index) => index !== selected));
                  onSelectedChange(Math.max(0, selected - 1));
                }}
              >
                <Trash2 size={14} />
                删除条目
              </button>
            </div>
          </>
        ) : (
          <div className="empty-state">
            <BookOpen size={34} />
            <h3>世界书为空</h3>
          </div>
        )}
      </div>
    </div>
  );
}
