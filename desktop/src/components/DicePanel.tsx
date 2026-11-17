import { useEffect, useState } from 'react';
import { Dices, History, LoaderCircle, Scale, Sigma, X } from './icons';
import { api } from '../lib/api';
import { checkDetail, checkHeadline, COC_DIFFICULTIES, difficultyLabel } from '../lib/dice';
import type { DiceCheck, DiceOpposed, DiceStat } from '../types';

interface Props { open: boolean; chatId: string | null; onClose: () => void; notify: (message: string) => void }

export function DicePanel({ open, chatId, onClose, notify }: Props) {
  const [tab, setTab] = useState<'check' | 'opposed' | 'log'>('check');
  // 检定（COC 1d100）：目标值 + 难度；dc/mode 仍供对抗检定使用。
  const [target, setTarget] = useState(50);
  const [difficulty, setDifficulty] = useState<'normal' | 'hard' | 'extreme'>('normal');
  const [dc, setDc] = useState(12);
  const [mode] = useState('normal');
  const [left, setLeft] = useState('1d20+3');
  const [right, setRight] = useState('1d20+1');
  const [check, setCheck] = useState<DiceCheck | null>(null);
  const [opposed, setOpposed] = useState<DiceOpposed | null>(null);
  const [log, setLog] = useState<Record<string, unknown>[]>([]);
  const [stats, setStats] = useState<DiceStat[]>([]);
  const [busy, setBusy] = useState(false);
  const refresh = async () => {
    if (!chatId) return;
    try { const [nextLog, nextStats] = await Promise.all([api.diceLog(chatId), api.diceStats(chatId)]); setLog(nextLog as unknown as Record<string, unknown>[]); setStats(nextStats); }
    catch (error) { notify(String(error)); }
  };
  useEffect(() => { if (open && chatId) void refresh(); }, [open, chatId]);
  if (!open || !chatId) return null;
  const runCheck = async () => {
    setBusy(true);
    try { setCheck(await api.diceCheck(chatId, '1d100', target, difficulty)); await refresh(); }
    catch (error) { notify(`掷骰失败：${String(error)}`); }
    finally { setBusy(false); }
  };
  const runOpposed = async () => {
    setBusy(true);
    try { setOpposed(await api.diceOpposed(chatId, left, right, dc, mode)); await refresh(); }
    catch (error) { notify(`对抗检定失败：${String(error)}`); }
    finally { setBusy(false); }
  };
  return <div className="dice-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
    <section className="dice-dialog">
      <header><div><span className="eyebrow">DICE & CHECKS</span><h2>骰盘</h2></div><div className="dice-tabs"><button className={tab === 'check' ? 'active' : ''} onClick={() => setTab('check')}><Dices size={14} />检定</button><button className={tab === 'opposed' ? 'active' : ''} onClick={() => setTab('opposed')}><Scale size={14} />对抗</button><button className={tab === 'log' ? 'active' : ''} onClick={() => setTab('log')}><History size={14} />骰志</button></div><button className="icon-button" onClick={onClose}><X size={18} /></button></header>
      {tab === 'check' && <div className="dice-body">
        <div className="dice-controls">
          <label>目标值<input type="number" value={target} onChange={(event) => setTarget(Number(event.target.value))} /></label>
          <label>难度<select value={difficulty} onChange={(event) => setDifficulty(event.target.value as 'normal' | 'hard' | 'extreme')}>{COC_DIFFICULTIES.map((item) => <option key={item.value} value={item.value}>{item.label}</option>)}</select></label>
          <button className="primary" disabled={busy} onClick={() => void runCheck()}>{busy ? <LoaderCircle size={15} className="spin" /> : <Dices size={15} />}掷骰</button>
        </div>
        {check && <div className={`dice-result ${check.success ? 'success' : 'fail'}`}><span className="eyebrow">{difficultyLabel(check.difficulty ?? check.mode)}</span><strong>{check.total}</strong><p>{check.text && check.text.trim() ? checkDetail(check) : `${checkHeadline(check)} · ${checkDetail(check)}`}</p><small>骰面 [{check.rolls.join(', ')}] · 保留 [{check.kept.join(', ')}] · 修正 {check.modifier >= 0 ? '+' : ''}{check.modifier}</small></div>}
        <div className="dice-tip">COC 检定固定掷 1d100：点数 ≤ 门槛即成功；普通 ≤目标值，困难 ≤目标值/2，极难 ≤目标值/5。骰志只记录本对话，不进模型提示词。</div>
      </div>}
      {tab === 'opposed' && <div className="dice-body">
        <div className="dice-controls opposed"><label>左方骰式<input value={left} onChange={(event) => setLeft(event.target.value)} /></label><label>右方骰式<input value={right} onChange={(event) => setRight(event.target.value)} /></label><label>DC<input type="number" value={dc} onChange={(event) => setDc(Number(event.target.value))} /></label><button className="primary" disabled={busy} onClick={() => void runOpposed()}>{busy ? <LoaderCircle size={15} className="spin" /> : <Scale size={15} />}开始对抗</button></div>
        {opposed && <div className="opposed-result"><article className={opposed.winner === 'left' ? 'winner' : ''}><span>左方</span><strong>{opposed.left.total}</strong><small>{opposed.left.expression}</small></article><span className="versus">VS</span><article className={opposed.winner === 'right' ? 'winner' : ''}><span>右方</span><strong>{opposed.right.total}</strong><small>{opposed.right.expression}</small></article><p>{opposed.winner === 'tie' ? '平局' : `胜者：${opposed.winner === 'left' ? '左方' : '右方'} · 差值 ${Math.abs(opposed.margin)}`}</p></div>}
      </div>}
      {tab === 'log' && <div className="dice-body"><div className="section-actions"><button onClick={() => void refresh()}><History size={14} />刷新</button></div>{stats.length > 0 && <div className="dice-stats"><Sigma size={15} /><div>{stats.map((item) => <span key={item.expression}>{item.expression}：{item.count} 次 · 平均 {item.average.toFixed(1)} · {item.low}–{item.high}</span>)}</div></div>}<div className="dice-log">{log.length === 0 ? <p className="muted">这个对话还没有骰子记录。</p> : log.map((item, index) => <article key={index}><span>{String(item.kind === 'opposed' ? '对抗' : '检定')}</span><strong>{String(item.expression ?? `${String((item.left as Record<string, unknown>)?.expression ?? '')} vs ${String((item.right as Record<string, unknown>)?.expression ?? '')}`)}</strong><small>{String(item.total ?? item.margin ?? '')} · {new Date(Number(item.at ?? 0)).toLocaleString('zh-CN')}</small></article>)}</div></div>}
    </section>
  </div>;
}
