import { useEffect, useState } from 'react';
import { Dices, History, ListChecks, LoaderCircle, Scale, Sigma, Trash2, X } from './icons';
import { Select } from './Select';
import { Segmented } from './Segmented';
import { Stepper } from './Stepper';
import { api } from '../lib/api';
import { checkDetail, checkHeadline, COC_DIFFICULTIES, difficultyLabel } from '../lib/dice';
import { isSubmitEnter } from '../lib/ime';
import type { AcuDiceState, DiceCheck, DiceOpposed, DiceStat } from '../types';

interface Props {
  open: boolean;
  chatId: string | null;
  onClose: () => void;
  notify: (message: string) => void;
  onFillDraft?: (text: string) => void;
  /** 正文这一楼的候选行动；和表驱动的选项合并后一起呈现（对齐 Kotlin `DiceTables.merge`：正文在前，表在后）。 */
  bodyOptions?: string[];
}

const QUICK_FORMULAS = ['1d100', '1d20', '2d6+3', '4d6kh3', '4dF'];
const TIE_RULE_OPTIONS = [
  { value: 'initiator_win', label: '发起方胜' },
  { value: 'initiator_lose', label: '发起方负' },
  { value: 'tie', label: '平局' },
];
const RULE_OPTIONS = [
  { value: 'coc', label: '百分骰 (1d100 ≤ 目标)' },
  { value: 'dnd', label: 'DND (1d20 ≥ DC)' },
];

export function DicePanel({ open, chatId, onClose, notify, onFillDraft, bodyOptions = [] }: Props) {
  const [tab, setTab] = useState<'check' | 'roll' | 'suggest' | 'opposed' | 'log'>('check');
  const [target, setTarget] = useState(50);
  const [difficulty, setDifficulty] = useState<'normal' | 'hard' | 'extreme'>('normal');
  const [formula, setFormula] = useState('2d6+3');
  const [rule, setRule] = useState<'coc' | 'dnd'>('coc');
  const [tieRule, setTieRule] = useState<'initiator_win' | 'initiator_lose' | 'tie'>('initiator_win');
  const [character, setCharacter] = useState('');
  const [attribute, setAttribute] = useState('');
  const [dc, setDc] = useState(12);
  const [mode] = useState('normal');
  const [left, setLeft] = useState('1d20+3');
  const [right, setRight] = useState('1d20+1');

  const [acuState, setAcuState] = useState<AcuDiceState | null>(null);
  const [rollResult, setRollResult] = useState<{ total: number; breakdown: string; rawDice: number[]; keptDice: number[] } | null>(null);
  const [check, setCheck] = useState<DiceCheck | null>(null);
  const [acuCheckMsg, setAcuCheckMsg] = useState('');
  const [suggestMsg, setSuggestMsg] = useState('');
  const [opposed, setOpposed] = useState<DiceOpposed | null>(null);
  const [acuContestMsg, setAcuContestMsg] = useState('');
  const [log, setLog] = useState<Record<string, unknown>[]>([]);
  const [stats, setStats] = useState<DiceStat[]>([]);
  const [busy, setBusy] = useState(false);

  const refresh = async () => {
    if (!chatId) return;
    try {
      const [nextLog, nextStats, nextAcu] = await Promise.all([
        api.diceLog(chatId).catch(() => []),
        api.diceStats(chatId).catch(() => []),
        typeof api.acuDiceState === 'function' ? api.acuDiceState(chatId).catch(() => null) : Promise.resolve(null),
      ]);
      setLog(nextLog as unknown as Record<string, unknown>[]);
      setStats(nextStats);
      if (nextAcu) {
        setAcuState(nextAcu);
        const nextChar = character && nextAcu.roster.includes(character) ? character : (nextAcu.roster[0] ?? '');
        if (nextChar !== character) setCharacter(nextChar);
        const charAttrs = Object.keys(nextAcu.attributesByCharacter[nextChar] ?? {});
        const nextAttr = attribute && charAttrs.includes(attribute) ? attribute : (charAttrs[0] ?? '');
        if (nextAttr !== attribute) setAttribute(nextAttr);
      }
    } catch (error) {
      notify(String(error));
    }
  };

  useEffect(() => {
    if (open && chatId) void refresh();
  }, [open, chatId]);

  if (!open || !chatId) return null;

  const roster = acuState?.roster ?? [];
  // 正文候选行动在前、表驱动在后，去重；Kotlin `DiceTables.merge` 同序。
  const mergedOptions = Array.from(new Set([...bodyOptions, ...(acuState?.options ?? [])])).filter(Boolean);
  const activeChar = character && roster.includes(character) ? character : (roster[0] ?? '');
  const charAttrs = acuState?.attributesByCharacter[activeChar] ?? {};
  const attrKeys = Object.keys(charAttrs);
  const activeAttr = attribute && attrKeys.includes(attribute) ? attribute : (attrKeys[0] ?? '');
  const attrValue = activeAttr ? charAttrs[activeAttr] : undefined;
  const attrSource = activeAttr ? acuState?.sourcesByCharacter[activeChar]?.[activeAttr] : undefined;

  const modifierForDifficulty = difficulty === 'extreme' ? -40 : difficulty === 'hard' ? -20 : 0;

  const toDiceCheck = (
    res: { message?: string; success?: boolean; total?: number; target?: number; margin?: number; rating?: string; dice?: { rawDice?: number[]; keptDice?: number[] } },
    fallbackTarget: number,
  ): DiceCheck => ({
    expression: rule === 'dnd' ? '1d20' : '1d100',
    total: Number(res.total ?? 0),
    rolls: res.dice?.rawDice ?? [],
    kept: res.dice?.keptDice ?? [],
    modifier: modifierForDifficulty,
    dc: Number(res.target ?? fallbackTarget),
    success: Boolean(res.success),
    margin: Number(res.margin ?? 0),
    mode: difficulty,
    target: Number(res.target ?? fallbackTarget),
    difficulty,
    tier: res.rating,
    text: res.message,
    candidates: [],
  });

  const runFormula = async (expr = formula) => {
    if (!expr.trim()) return;
    setBusy(true);
    try {
      const res = (await api.acuDiceCall(chatId, 'roll', { formula: expr })) as {
        total: number;
        breakdown: string;
        rawDice: number[];
        keptDice: number[];
      };
      setRollResult(res);
      await refresh();
    } catch (error) {
      notify(`掷骰失败：${String(error)}`);
    } finally {
      setBusy(false);
    }
  };

  const runAttributeCheck = async () => {
    if (!activeAttr || attrValue === undefined) return;
    setBusy(true);
    try {
      const res = (await api.acuDiceCall(chatId, 'check', {
        name: activeChar,
        attribute: activeAttr,
        targetValue: attrValue,
        modifier: modifierForDifficulty,
        rule,
      })) as { message?: string; success?: boolean; total?: number; die?: number; target?: number; margin?: number; rating?: string; dice?: { rawDice?: number[]; keptDice?: number[] } };
      setAcuCheckMsg(res.message ?? '');
      setCheck(toDiceCheck(res, attrValue));
      await refresh();
    } catch (error) {
      notify(`属性检定失败：${String(error)}`);
    } finally {
      setBusy(false);
    }
  };

  const runAttributeContest = async () => {
    if (!activeAttr) return;
    const opponent = roster.find(
      (name) => name !== activeChar && acuState?.attributesByCharacter[name]?.[activeAttr] !== undefined,
    );
    if (!opponent) {
      notify(`没有另一个带「${activeAttr}」的角色，对抗检定需要双方。`);
      return;
    }
    setBusy(true);
    try {
      const res = (await api.acuDiceCall(chatId, 'contest', {
        left: { name: activeChar, attribute: activeAttr },
        right: { name: opponent, attribute: activeAttr },
        rule: tieRule,
      })) as { message?: string };
      setAcuContestMsg(res.message ?? '');
      await refresh();
    } catch (error) {
      notify(`角色对抗失败：${String(error)}`);
    } finally {
      setBusy(false);
    }
  };

  const runCheck = async () => {
    setBusy(true);
    try {
      if (typeof api.acuDiceCall === 'function') {
        const res = (await api.acuDiceCall(chatId, 'check', {
          targetValue: target,
          modifier: modifierForDifficulty,
          rule,
        })) as { message?: string; success?: boolean; total?: number; target?: number; margin?: number; rating?: string; dice?: { rawDice?: number[]; keptDice?: number[] } };
        setAcuCheckMsg(res.message ?? '');
        setCheck(toDiceCheck(res, target));
      } else {
        setCheck(await api.diceCheck(chatId, '1d100', target, difficulty));
      }
      await refresh();
    } catch (error) {
      notify(`掷骰失败：${String(error)}`);
    } finally {
      setBusy(false);
    }
  };

  const runSuggestion = async (command: string) => {
    setBusy(true);
    try {
      const text = await api.acuDiceCall(chatId, 'runCommand', { command });
      setSuggestMsg(String(text ?? ''));
      await refresh();
    } catch (error) {
      notify(String(error));
    } finally {
      setBusy(false);
    }
  };

  const runOpposed = async () => {
    setBusy(true);
    try {
      setOpposed(await api.diceOpposed(chatId, left, right, dc, mode));
      await refresh();
    } catch (error) {
      notify(`对抗检定失败：${String(error)}`);
    } finally {
      setBusy(false);
    }
  };

  const clearHistory = async () => {
    setBusy(true);
    try {
      if (typeof api.acuDiceCall === 'function') {
        await api.acuDiceCall(chatId, 'clear', {});
      }
      setRollResult(null);
      setAcuCheckMsg('');
      setAcuContestMsg('');
      setSuggestMsg('');
      await refresh();
      notify('本轮 AcuDice 记录已清空');
    } catch (error) {
      notify(String(error));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="dice-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
      <section className="dice-dialog">
        <header>
          <div>
            <h2>骰盘</h2>
            {acuState && acuState.pendingCount > 0 && (
              <small className="muted">待注入下轮正文：{acuState.pendingCount} 条</small>
            )}
          </div>
          <div className="dice-tabs">
            <button className={tab === 'check' ? 'active' : ''} onClick={() => setTab('check')}><Dices size={14} />检定</button>
            <button className={tab === 'roll' ? 'active' : ''} onClick={() => setTab('roll')}><Dices size={14} />自由掷骰</button>
            <button className={tab === 'suggest' ? 'active' : ''} onClick={() => setTab('suggest')}><ListChecks size={14} />建议与选项</button>
            <button className={tab === 'opposed' ? 'active' : ''} onClick={() => setTab('opposed')}><Scale size={14} />对抗</button>
            <button className={tab === 'log' ? 'active' : ''} onClick={() => setTab('log')}><History size={14} />骰志</button>
          </div>
          <button className="icon-button" onClick={onClose} aria-label="关闭骰盘"><X size={18} /></button>
        </header>

        {tab === 'check' && (
          <div className="dice-body">
            {roster.length > 0 && attrKeys.length > 0 && (
              <div className="dice-controls">
                <label>
                  角色
                  <Select
                    value={activeChar}
                    onChange={(val) => {
                      setCharacter(val);
                      const nextAttrs = Object.keys(acuState?.attributesByCharacter[val] ?? {});
                      setAttribute(nextAttrs[0] ?? '');
                    }}
                    options={roster.map((name) => ({ value: name, label: name }))}
                    ariaLabel="角色"
                  />
                </label>
                <label>
                  属性{attrValue !== undefined ? `（${attrValue} · ${attrSource}）` : ''}
                  <Select
                    value={activeAttr}
                    onChange={setAttribute}
                    options={attrKeys.map((key) => ({ value: key, label: `${key}（${charAttrs[key]}）` }))}
                    ariaLabel="属性"
                  />
                </label>
                <label>
                  规则
                  <Segmented compact value={rule} onChange={(v) => setRule(v as 'coc' | 'dnd')} options={RULE_OPTIONS} ariaLabel="规则" />
                </label>
                <div className="dice-quick" style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
                  <button className="primary" disabled={busy || attrValue === undefined} onClick={() => void runAttributeCheck()}>
                    {busy ? <LoaderCircle size={15} className="spin" /> : <Dices size={15} />}属性检定
                  </button>
                  <button className="secondary" disabled={busy || attrValue === undefined} onClick={() => void runAttributeContest()}>
                    <Scale size={15} />角色对抗
                  </button>
                  <Segmented
                    compact
                    value={tieRule}
                    onChange={(v) => setTieRule(v as 'initiator_win' | 'initiator_lose' | 'tie')}
                    options={TIE_RULE_OPTIONS}
                    ariaLabel="平局规则"
                  />
                </div>
              </div>
            )}

            <div className="dice-controls" style={{ marginTop: roster.length > 0 ? 12 : 0 }}>
              <label>目标值<Stepper value={target} min={1} max={100} step={5} ariaLabel="目标值" onChange={setTarget} /></label>
              <label>难度<Segmented compact value={difficulty} onChange={(val) => setDifficulty(val as 'normal' | 'hard' | 'extreme')} options={COC_DIFFICULTIES.map((item) => ({ value: item.value, label: item.label }))} ariaLabel="难度" /></label>
              <button className="primary" disabled={busy} onClick={() => void runCheck()}>{busy ? <LoaderCircle size={15} className="spin" /> : <Dices size={15} />}掷骰</button>
            </div>

            {acuContestMsg && <div className="dice-tip">{acuContestMsg}</div>}
            {check && (
              <div className={`dice-result ${check.success ? 'success' : 'fail'}`}>
                <span className="eyebrow">{difficultyLabel(check.difficulty ?? check.mode)}</span>
                <strong>{check.total}</strong>
                <p>{acuCheckMsg || (check.text && check.text.trim() ? checkDetail(check) : `${checkHeadline(check)} · ${checkDetail(check)}`)}</p>
                <small>骰面 [{check.rolls.join(', ')}] · 保留 [{check.kept.join(', ')}] · 修正 {check.modifier >= 0 ? '+' : ''}{check.modifier}</small>
              </div>
            )}
            <div className="dice-tip">
              {acuState?.hasTables
                ? `属性书来源（记录表优先、MVU 补充）：${acuState.describe}`
                : '掷出的结果会作为【本轮掷骰】注入下一轮正文提示词（只消费一次），记录表无数据时可在下方填显式目标值。'}
            </div>
          </div>
        )}

        {tab === 'roll' && (
          <div className="dice-body">
            <div className="dice-controls">
              <label>
                骰子表达式（如 2d6+1d4+3、4d6kh3、d%、4dF）
                <input value={formula} onChange={(event) => setFormula(event.target.value)} onKeyDown={(event) => { if (isSubmitEnter(event)) void runFormula(); }} />
              </label>
              <button className="primary" disabled={busy || !formula.trim()} onClick={() => void runFormula()}>
                {busy ? <LoaderCircle size={15} className="spin" /> : <Dices size={15} />}掷骰
              </button>
              <div className="dice-quick">
                {QUICK_FORMULAS.map((preset) => (
                  <button key={preset} type="button" onClick={() => { setFormula(preset); void runFormula(preset); }}>{preset}</button>
                ))}
              </div>
            </div>
            {rollResult && (
              <div className="dice-result success">
                <strong>{rollResult.total}</strong>
                <p>{rollResult.breakdown}</p>
                <small>骰面 [{rollResult.rawDice.join(', ')}] · 保留 [{rollResult.keptDice.join(', ')}]</small>
              </div>
            )}
          </div>
        )}

        {tab === 'suggest' && (
          <div className="dice-body">
            <h3>检定建议（来自记录表）</h3>
            {suggestMsg && <div className="dice-tip">{suggestMsg}</div>}
            {!acuState || acuState.suggestions.length === 0 ? (
              <p className="muted">当前记录表暂无「检定建议」条目。</p>
            ) : (
              <div className="dice-log">
                {acuState.suggestions.map((item, idx) => (
                  <article key={`${item.command}-${idx}`}>
                    <span>{item.fixed ? '固定' : '建议'}</span>
                    <div>
                      <strong>{item.label}</strong>
                      <small style={{ display: 'block' }}>{item.caption}</small>
                      {item.error && <small className="error-text">{item.error}</small>}
                      {!item.error && item.unknownDifficulty && (
                        <small className="muted">难度「{item.unknownDifficulty}」看不懂，按普通（+0）算</small>
                      )}
                    </div>
                    <button className="secondary" disabled={busy || Boolean(item.error)} onClick={() => void runSuggestion(item.command)}>执行</button>
                  </article>
                ))}
              </div>
            )}

            <h3 style={{ marginTop: 16 }}>行动选项（正文 + 选项表 / 交互列）</h3>
            {mergedOptions.length === 0 ? (
              <p className="muted">当前没有候选行动：正文没给 &lt;options&gt;，记录表里也没有选项表 / 交互列。</p>
            ) : (
              <div className="dice-quick">
                {mergedOptions.map((opt) => (
                  <button key={opt} type="button" onClick={() => onFillDraft?.(opt)}>{opt}</button>
                ))}
              </div>
            )}
          </div>
        )}

        {tab === 'opposed' && (
          <div className="dice-body">
            <div className="dice-controls opposed">
              <label>左方骰式<input value={left} onChange={(event) => setLeft(event.target.value)} /></label>
              <label>右方骰式<input value={right} onChange={(event) => setRight(event.target.value)} /></label>
              <label>DC<Stepper value={dc} min={1} max={30} step={1} ariaLabel="DC" onChange={setDc} /></label>
              <button className="primary" disabled={busy} onClick={() => void runOpposed()}>{busy ? <LoaderCircle size={15} className="spin" /> : <Scale size={15} />}开始对抗</button>
            </div>
            {opposed && (
              <div className="opposed-result">
                <article className={opposed.winner === 'left' ? 'winner' : ''}><span>左方</span><strong>{opposed.left.total}</strong><small>{opposed.left.expression}</small></article>
                <span className="versus">VS</span>
                <article className={opposed.winner === 'right' ? 'winner' : ''}><span>右方</span><strong>{opposed.right.total}</strong><small>{opposed.right.expression}</small></article>
                <p>{opposed.winner === 'tie' ? '平局' : `胜者：${opposed.winner === 'left' ? '左方' : '右方'} · 差值 ${Math.abs(opposed.margin)}`}</p>
              </div>
            )}
          </div>
        )}

        {tab === 'log' && (
          <div className="dice-body">
            <div className="section-actions">
              <button onClick={() => void refresh()}><History size={14} />刷新</button>
              <button onClick={() => void clearHistory()} disabled={busy}><Trash2 size={14} />清空本轮 AcuDice</button>
            </div>
            {stats.length > 0 && (
              <div className="dice-stats">
                <Sigma size={15} />
                <div>{stats.map((item) => <span key={item.expression}>{item.expression}：{item.count} 次 · 平均 {item.average.toFixed(1)} · {item.low}–{item.high}</span>)}</div>
              </div>
            )}
            <div className="dice-log">
              {acuState?.history?.map((entry, idx) => (
                <article key={`acu-${idx}`}>
                  <span>{entry.historyType}</span>
                  <strong>{entry.summary}</strong>
                  <small>{new Date(Number(entry.timestamp ?? 0)).toLocaleTimeString('zh-CN')}</small>
                </article>
              ))}
              {(!acuState?.history?.length && log.length === 0) ? (
                <p className="muted">当前对话暂无掷骰记录。</p>
              ) : (
                log.map((item, index) => (
                  <article key={`db-${index}`}>
                    <span>{String(item.kind === 'opposed' ? '对抗' : '检定')}</span>
                    <strong>{String(item.expression ?? `${String((item.left as Record<string, unknown>)?.expression ?? '')} vs ${String((item.right as Record<string, unknown>)?.expression ?? '')}`)}</strong>
                    <small>{String(item.total ?? item.margin ?? '')} · {new Date(Number(item.at ?? 0)).toLocaleString('zh-CN')}</small>
                  </article>
                ))
              )}
            </div>
          </div>
        )}
      </section>
    </div>
  );
}
