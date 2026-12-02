import { BookOpen, CheckCircle2, FileJson, LoaderCircle, Sparkles, XCircle } from '../icons';
import { FIXED_ACCEPT_TITLES, groupReviewItems } from '../../lib/workbench';
import type { CardProfile, Inventory, WorkbenchTrialResult } from '../../types';

export function InventoryPanel({ inventory }: { inventory: Inventory | null }) {
  if (!inventory) {
    return (
      <div className="empty-state">
        <h3>暂无盘点结果</h3>
        <p>点击「一键初始化」，由程序统计角色卡部件与协议标记。</p>
      </div>
    );
  }
  return (
    <section className="workbench-panel">
      <header>
        <div>
          <h3>盘点</h3>
          <p className="muted">本地统计（不调用模型）：角色卡规格、部件清单与正则输出标记。</p>
        </div>
      </header>
      <div className="sheet-plan-list">
        {inventory.facts.map((fact, index) => (
          <article key={index}>
            <p>{fact}</p>
          </article>
        ))}
      </div>
      {inventory.markers.length > 0 && <p className="muted">协议标记：{inventory.markers.join(' / ')}</p>}
    </section>
  );
}

export function Editor({
  title,
  value,
  onChange,
  hint,
  onRun,
  busy,
}: {
  title: string;
  value: string;
  onChange: (value: string) => void;
  hint?: string;
  onRun?: () => void;
  busy?: boolean;
}) {
  return (
    <section className="workbench-panel">
      <header>
        <div>
          <h3>{title}</h3>
          {hint && <p className="muted">{hint}</p>}
        </div>
        {onRun && (
          <button className="secondary" disabled={busy} onClick={onRun}>
            {busy ? <LoaderCircle size={14} className="spin" /> : <Sparkles size={14} />}
            运行当前步骤
          </button>
        )}
      </header>
      <textarea
        className="workbench-editor"
        rows={18}
        value={value}
        onChange={(event) => onChange(event.target.value)}
        placeholder="暂无内容，可手动编辑或运行当前步骤由模型生成。"
      />
    </section>
  );
}

export function ReadAnalyzePanel({
  profile,
  onChange,
  onRun,
  busy,
}: {
  profile: CardProfile;
  onChange: (next: Partial<CardProfile>) => void;
  onRun: () => void;
  busy: boolean;
}) {
  const contract = profile.contract as { goal?: string; keep?: string[]; accept?: string[] };
  const update = (next: Partial<typeof contract>) => onChange({ contract: { ...contract, ...next } });
  return (
    <>
      <Editor
        title="结构分析"
        value={profile.analysis}
        onChange={(value) => onChange({ analysis: value })}
        hint="精读卡片后整合成的结构分析，作为后续改造的共同背景。"
        onRun={onRun}
        busy={busy}
      />
      <section className="workbench-panel">
        <h3>写作契约</h3>
        <label>
          目标
          <input value={contract.goal ?? ''} onChange={(event) => update({ goal: event.target.value })} />
        </label>
        <label>
          不可改变
          <textarea
            rows={5}
            value={(contract.keep ?? []).join('\n')}
            onChange={(event) => update({ keep: event.target.value.split('\n').filter(Boolean) })}
          />
        </label>
        <div>
          <span className="eyebrow">验收项（固定项 + 模型追加项，只读）</span>
          <ul className="verify-list">
            {FIXED_ACCEPT_TITLES.map((title) => (
              <article key={title} className="pass">
                <CheckCircle2 size={15} />
                <span>
                  <strong>{title}</strong>
                  <small>程序固定项</small>
                </span>
              </article>
            ))}
            {profile.acceptAdded.map((item) => (
              <article key={item} className="pass">
                <CheckCircle2 size={15} />
                <span>
                  <strong>{item}</strong>
                  <small>模型追加项</small>
                </span>
              </article>
            ))}
            {profile.acceptRejected.map((item) => (
              <article key={item.item} className="fail">
                <XCircle size={15} />
                <span>
                  <strong>{item.item}</strong>
                  <small>被拒：{item.reason}</small>
                </span>
              </article>
            ))}
          </ul>
        </div>
      </section>
    </>
  );
}

function GuideEditor({ profile, onChange }: { profile: CardProfile; onChange: (next: Partial<CardProfile>) => void }) {
  const guide = profile.guidance;
  const set = (key: keyof typeof guide, value: string) => onChange({ guidance: { ...guide, [key]: value } });
  return (
    <section className="workbench-panel">
      <header>
        <div>
          <h3>阶段要求</h3>
          <p className="muted">分别注入构思、正文与填表阶段的系统提示词。</p>
        </div>
      </header>
      {([
        ['plan', '构思阶段'],
        ['write', '正文阶段'],
        ['update', '填表阶段'],
      ] as const).map(([key, label]) => (
        <label key={key}>
          {label}
          <textarea rows={5} value={guide[key]} onChange={(event) => set(key, event.target.value)} />
        </label>
      ))}
    </section>
  );
}

function SheetPlan({ profile, onChange }: { profile: CardProfile; onChange: (next: Partial<CardProfile>) => void }) {
  return (
    <section className="workbench-panel">
      <header>
        <div>
          <h3>记录表（只读）</h3>
          <p className="muted">角色卡工作台不生成也不修改记录表；表格定制请到「表格」标签的「一键定制表格」</p>
        </div>
      </header>
      {profile?.sheets?.length ? (
        <div className="sheet-plan-list">
          {profile.sheets.map((sheet) => (
            <article key={sheet.name}>
              <strong>{sheet.name}</strong>
              <p>{sheet.note}</p>
              <pre>{sheet.ddl}</pre>
            </article>
          ))}
        </div>
      ) : (
        <div className="empty-state">
          <h3>本卡无专属记录表</h3>
          <p>当前沿用全局表格模板。要定制记录表，请到「表格」标签运行「一键定制表格」。</p>
        </div>
      )}
      {profile?.sheets?.length ? (
        <div className="section-actions">
          <button className="secondary" onClick={() => onChange({ sheets: null })}>
            清空方案，沿用全局表格
          </button>
        </div>
      ) : null}
    </section>
  );
}

export function SheetsGuidePanel({
  profile,
  onChange,
  onRun,
  busy,
}: {
  profile: CardProfile;
  onChange: (next: Partial<CardProfile>) => void;
  onRun: () => void;
  busy: boolean;
}) {
  return (
    <>
      <SheetPlan profile={profile} onChange={onChange} />
      <GuideEditor profile={profile} onChange={onChange} />
      <div className="section-actions">
        <button className="secondary" disabled={busy} onClick={onRun}>
          {busy ? <LoaderCircle size={14} className="spin" /> : <BookOpen size={14} />}
          重新生成阶段要求
        </button>
      </div>
    </>
  );
}

export function BookPanel({
  profile,
  onRun,
  busy,
}: {
  profile: CardProfile | null;
  onRun: () => void;
  busy: boolean;
}) {
  const entries = Array.isArray(profile?.book) ? (profile.book as unknown[]) : [];
  return (
    <section className="workbench-panel">
      <header>
        <div>
          <h3>世界书改动</h3>
          <p className="muted">条目改写、停用、新增与关键词调整（无变更时为空数组）。</p>
        </div>
        <button className="secondary" disabled={busy} onClick={onRun}>
          {busy ? <LoaderCircle size={14} className="spin" /> : <BookOpen size={14} />}
          重新检查世界书
        </button>
      </header>
      {entries.length ? (
        <div className="sheet-plan-list">
          {entries.map((entry, index) => (
            <article key={index}>
              <pre>{JSON.stringify(entry, null, 2)}</pre>
            </article>
          ))}
        </div>
      ) : (
        <div className="empty-state">
          <h3>暂无世界书变更</h3>
          <p>运行当前步骤由模型检查世界书；无需调整时输出空数组。</p>
        </div>
      )}
    </section>
  );
}

export function RegexOpeningPanel({
  profile,
  onRun,
  busy,
}: {
  profile: CardProfile | null;
  onRun: () => void;
  busy: boolean;
}) {
  const regexEntries = Array.isArray(profile?.regex) ? (profile.regex as unknown[]) : [];
  const openings = Object.entries(profile?.openings ?? {});
  return (
    <>
      <section className="workbench-panel">
        <header>
          <div>
            <h3>正则适配</h3>
            <p className="muted">不修改聊天预设；兼容旧标签的正则需同时匹配新旧格式。</p>
          </div>
          <button className="secondary" disabled={busy} onClick={onRun}>
            {busy ? <LoaderCircle size={14} className="spin" /> : <FileJson size={14} />}
            重新生成正则适配
          </button>
        </header>
        {regexEntries.length ? (
          <div className="sheet-plan-list">
            {regexEntries.map((entry, index) => (
              <article key={index}>
                <pre>{JSON.stringify(entry, null, 2)}</pre>
              </article>
            ))}
          </div>
        ) : (
          <p className="muted">沿用原卡正则。</p>
        )}
      </section>
      <section className="workbench-panel">
        <h3>开场白（原样保留）</h3>
        <p className="muted">开场白文本与标签一律保持原卡原样，旧标签兼容由上方正则兜底。</p>
        <div className="opening-preview">
          {openings.map(([id, text]) => (
            <article key={id}>
              <strong>{id === 'primary' ? '主开场' : id}</strong>
              <p>{text.slice(0, 300)}</p>
            </article>
          ))}
          {openings.length === 0 && <p className="muted">暂无开场白</p>}
        </div>
      </section>
    </>
  );
}

export function TrialResultCard({ result }: { result: WorkbenchTrialResult }) {
  return (
    <div className="workbench-analysis-box" style={{ marginTop: 10 }}>
      <div className="workbench-audit-strip" style={{ marginBottom: 6 }}>
        {result.checks.map((c) => (
          <span key={c.id} className={`audit-pill ${c.pass ? 'pass' : 'warn'}`}>
            {c.pass ? <CheckCircle2 size={12} /> : <XCircle size={12} />}
            {c.label}
          </span>
        ))}
        <span className="audit-pill">{(result.elapsedMs / 1000).toFixed(1)}s</span>
      </div>
      <div style={{ color: 'var(--text)', lineHeight: 1.65 }}>{result.reply}</div>
    </div>
  );
}

export function VerifyList({
  profile,
  onRun,
  onTrial,
  trialResult,
  busy,
  trialBusy,
}: {
  profile: CardProfile | null;
  onRun: () => void;
  onTrial: () => void;
  trialResult: WorkbenchTrialResult | null;
  busy: boolean;
  trialBusy: boolean;
}) {
  const grouped = groupReviewItems(profile?.review ?? []);
  const renderRow = (item: { item: string; pass: boolean; note: string }) => (
    <article key={`${item.item}-${item.note}`} className={item.pass ? 'pass' : 'fail'}>
      {item.pass ? <CheckCircle2 size={15} /> : <XCircle size={15} />}
      <span>
        <strong>{item.item}</strong>
        {item.note && <small>{item.note}</small>}
      </span>
    </article>
  );
  return (
    <section className="workbench-panel">
      <header>
        <div>
          <h3>验收修正</h3>
        </div>
        <div style={{ display: 'flex', gap: 6 }}>
          <button className="secondary" disabled={busy || trialBusy} onClick={onTrial}>
            {trialBusy ? <LoaderCircle size={14} className="spin" /> : <Sparkles size={14} />}
            试跑 1 轮
          </button>
          <button className="secondary" disabled={busy || trialBusy} onClick={onRun}>
            {busy ? <LoaderCircle size={14} className="spin" /> : <CheckCircle2 size={14} />}
            重新验收
          </button>
        </div>
      </header>
      {trialResult && <TrialResultCard result={trialResult} />}
      {profile?.review.length ? (
        <>
          <h4>程序固定项（{grouped.fixed.length}）</h4>
          <div className="verify-list">{grouped.fixed.map(renderRow)}</div>
          <h4>模型追加项（{grouped.added.length}）</h4>
          <div className="verify-list">
            {grouped.added.length ? grouped.added.map(renderRow) : <p className="muted">暂无追加验收项。</p>}
          </div>
          <h4>被拒项（{grouped.rejected.length}）</h4>
          <div className="verify-list">
            {grouped.rejected.length ? grouped.rejected.map(renderRow) : <p className="muted">暂无被拒项。</p>}
          </div>
        </>
      ) : (
        <div className="empty-state">
          <h3>暂无验收结果</h3>
          <p>先完成读卡分析与阶段要求，再运行验收修正。</p>
        </div>
      )}
    </section>
  );
}
