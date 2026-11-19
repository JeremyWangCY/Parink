import { useEffect, useState } from 'react';
import { Clapperboard, Lightbulb, ListChecks, LoaderCircle, Plus, Save, Trash2, X } from './icons';
import { Select } from './Select';
import { api } from '../lib/api';
import type { ChatScriptState, PlotThread, StoryState } from '../types';

interface Props { open: boolean; chatId: string | null; onClose: () => void; notify: (message: string) => void }

const empty: StoryState = { threads: [], clues: [], options: [], script: null };

export function StoryPanel({ open, chatId, onClose, notify }: Props) {
  const [story, setStory] = useState<StoryState>(empty);
  const [plotThreads, setPlotThreads] = useState<PlotThread[]>([]);
  const [scriptState, setScriptState] = useState<ChatScriptState | null>(null);
  const [expandedChunk, setExpandedChunk] = useState<number | null>(null);
  const [seeking, setSeeking] = useState(false);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    if (!open || !chatId) return;
    setExpandedChunk(null);
    void api.storyGet(chatId).then(setStory).catch((error) => notify(String(error)));
    void api.listPlotThreads(chatId).then(setPlotThreads).catch(() => setPlotThreads([]));
    if (typeof api.chatScriptState === 'function') {
      void api.chatScriptState(chatId).then(setScriptState).catch(() => setScriptState(null));
    } else {
      setScriptState(null);
    }
  }, [open, chatId, notify]);
  if (!open || !chatId) return null;
  const save = async () => {
    setBusy(true);
    try {
      await Promise.all([
        api.storySave(chatId, story),
        api.savePlotThreads(chatId, plotThreads).catch(() => []),
      ]);
      notify('剧情设定与伏笔表已保存，将在下一轮生成时生效');
    } catch (error) { notify(`保存失败：${String(error)}`); }
    finally { setBusy(false); }
  };
  const seekTo = async (start: number) => {
    if (typeof api.seekChatScript !== 'function') return;
    setSeeking(true);
    try {
      const next = await api.seekChatScript(chatId, start);
      setScriptState(next);
      setExpandedChunk(null);
      notify('剧本进度已定位，下一轮将从这段继续');
    } catch (error) {
      notify(`定位失败：${String(error)}`);
    } finally {
      setSeeking(false);
    }
  };
  const id = () => Math.random().toString(36).slice(2, 9);
  return <div className="story-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
    <section className="story-dialog">
      <header><div><h2>剧情工具</h2></div><button className="icon-button" onClick={onClose}><X size={18} /></button></header>
      <div className="story-grid">
        <section><header><ListChecks size={16} /><h3>剧情线程</h3><button onClick={() => setStory({ ...story, threads: [...story.threads, { id: id(), title: '', status: '进行中', note: '', next: '' }] })}><Plus size={14} />添加</button></header>
          {story.threads.map((thread, index) => <article key={thread.id}><div className="story-row"><input value={thread.title} placeholder="线程标题" onChange={(event) => setStory({ ...story, threads: story.threads.map((item, i) => i === index ? { ...item, title: event.target.value } : item) })} /><Select value={thread.status} onChange={(status) => setStory({ ...story, threads: story.threads.map((item, i) => i === index ? { ...item, status } : item) })} ariaLabel="剧情线程状态" options={['进行中', '已解决', '暂停', '失败'].map((status) => ({ value: status, label: status }))} /><button className="story-delete-btn" onClick={() => setStory({ ...story, threads: story.threads.filter((_, i) => i !== index) })} aria-label="删除线程"><Trash2 size={13} /></button></div><input value={thread.note} placeholder="现状 / 关系" onChange={(event) => setStory({ ...story, threads: story.threads.map((item, i) => i === index ? { ...item, note: event.target.value } : item) })} /><input value={thread.next} placeholder="下一步 / 未完成动作" onChange={(event) => setStory({ ...story, threads: story.threads.map((item, i) => i === index ? { ...item, next: event.target.value } : item) })} /></article>)}
        </section>
        <section><header><Lightbulb size={16} /><h3>伏笔与线索</h3><button onClick={() => setStory({ ...story, clues: [...story.clues, { id: id(), title: '', detail: '', state: '未揭示' }] })}><Plus size={14} />添加</button></header>
          {story.clues.map((clue, index) => <article key={clue.id}><div className="story-row"><input value={clue.title} placeholder="线索" onChange={(event) => setStory({ ...story, clues: story.clues.map((item, i) => i === index ? { ...item, title: event.target.value } : item) })} /><Select value={clue.state} onChange={(state) => setStory({ ...story, clues: story.clues.map((item, i) => i === index ? { ...item, state } : item) })} ariaLabel="线索状态" options={['未揭示', '已提示', '已揭示', '已回收'].map((state) => ({ value: state, label: state }))} /><button className="story-delete-btn" onClick={() => setStory({ ...story, clues: story.clues.filter((_, i) => i !== index) })} aria-label="删除线索"><Trash2 size={13} /></button></div><textarea rows={2} value={clue.detail} placeholder="细节 / 出现位置" onChange={(event) => setStory({ ...story, clues: story.clues.map((item, i) => i === index ? { ...item, detail: event.target.value } : item) })} /></article>)}
        </section>
        <section><header><ListChecks size={16} /><h3>可选行动</h3></header><textarea rows={7} value={story.options.join('\n')} onChange={(event) => setStory({ ...story, options: event.target.value.split('\n').filter((line) => line.trim()) })} placeholder="每行一项，生成时仅作参考" /></section>
        <section>
          <header>
            <Clapperboard size={16} />
            <h3>{scriptState ? `绑定剧本 · ${scriptState.name}` : '剧本'}</h3>
            {scriptState && (
              <span className="muted" style={{ marginLeft: 'auto' }}>
                {scriptState.percent}% · {scriptState.currentChunk + 1}/{scriptState.chunks.length}
              </span>
            )}
          </header>
          {scriptState ? (
            <div className="script-sheet-list">
              {scriptState.chunks.map((chunk) => {
                const active = chunk.index === scriptState.currentChunk;
                const openChunk = expandedChunk === chunk.index;
                return (
                  <article
                    key={chunk.index}
                    className={`script-chunk ${active ? 'active' : ''}`}
                    onClick={() => setExpandedChunk(openChunk ? null : chunk.index)}
                  >
                    <div className="script-chunk-head">
                      <span>#{chunk.index + 1}{active ? ' · 当前进度' : ''}</span>
                      <p>{openChunk ? chunk.text : chunk.preview}</p>
                    </div>
                    {openChunk && (
                      <div className="script-chunk-actions" onClick={(e) => e.stopPropagation()}>
                        <button type="button" className="primary" disabled={seeking} onClick={() => void seekTo(chunk.start)}>
                          从这里继续
                        </button>
                      </div>
                    )}
                  </article>
                );
              })}
            </div>
          ) : (
            <>
              <div className="story-row">
                <input value={story.script?.name ?? ''} placeholder="剧本名" onChange={(event) => setStory({ ...story, script: { ...(story.script ?? { name: '', text: '', progress: 0 }), name: event.target.value } })} />
                <label className="story-progress">进度<input type="range" min={0} max={100} step={1} value={story.script?.progress ?? 0} onChange={(event) => setStory({ ...story, script: { ...(story.script ?? { name: '', text: '', progress: 0 }), progress: Number(event.target.value) } })} /><output>{story.script?.progress ?? 0}%</output></label>
              </div>
              <textarea rows={10} value={story.script?.text ?? ''} placeholder="当前进度附近的剧本片段（生成时仅作方向参考）" onChange={(event) => setStory({ ...story, script: { name: story.script?.name ?? '', text: event.target.value, progress: story.script?.progress ?? 0 } })} />
            </>
          )}
        </section>
        <section style={{ gridColumn: '1 / -1' }}>
          <header><Lightbulb size={16} /><h3>Agent 伏笔表（自动随楼层增删回滚）</h3><button onClick={() => setPlotThreads([...plotThreads, { id: (plotThreads.reduce((max, item) => Math.max(max, item.id), 0)) + 1, text: '', opened: 1, payoff: '', closed: null }])}><Plus size={14} />添加</button></header>
          {plotThreads.map((item, index) => (
            <article key={item.id}>
              <div className="story-row">
                <span className="muted">#{item.id} · 第 {item.opened} 楼</span>
                <input value={item.text} placeholder="伏笔内容" onChange={(event) => setPlotThreads(plotThreads.map((t, i) => i === index ? { ...t, text: event.target.value } : t))} />
                <button type="button" onClick={() => setPlotThreads(plotThreads.map((t, i) => i === index ? { ...t, closed: t.closed == null ? t.opened : null } : t))}>{item.closed == null ? '未收' : `第 ${item.closed} 楼已收`}</button>
                <button className="story-delete-btn" onClick={() => setPlotThreads(plotThreads.filter((_, i) => i !== index))} aria-label="删除伏笔"><Trash2 size={13} /></button>
              </div>
              <input value={item.payoff} placeholder="预期回收方式（可空）" onChange={(event) => setPlotThreads(plotThreads.map((t, i) => i === index ? { ...t, payoff: event.target.value } : t))} />
            </article>
          ))}
        </section>
      </div>
      <footer><span /><div><button onClick={() => setStory(empty)}>清空</button><button className="primary" disabled={busy} onClick={() => void save()}>{busy ? <LoaderCircle size={15} className="spin" /> : <Save size={15} />}保存剧情工具</button></div></footer>
    </section>
  </div>;
}
