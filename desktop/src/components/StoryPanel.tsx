import { useEffect, useState } from 'react';
import { Clapperboard, Lightbulb, ListChecks, LoaderCircle, Plus, Save, Trash2, X } from './icons';
import { api } from '../lib/api';
import type { StoryState } from '../types';

interface Props { open: boolean; chatId: string | null; onClose: () => void; notify: (message: string) => void }

const empty: StoryState = { threads: [], clues: [], options: [], script: null };

export function StoryPanel({ open, chatId, onClose, notify }: Props) {
  const [story, setStory] = useState<StoryState>(empty);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    if (open && chatId) void api.storyGet(chatId).then(setStory).catch((error) => notify(String(error)));
  }, [open, chatId, notify]);
  if (!open || !chatId) return null;
  const save = async () => {
    setBusy(true);
    try { await api.storySave(chatId, story); notify('剧情工具已保存，下一轮生成会带上'); }
    catch (error) { notify(`保存失败：${String(error)}`); }
    finally { setBusy(false); }
  };
  const id = () => Math.random().toString(36).slice(2, 9);
  return <div className="story-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
    <section className="story-dialog">
      <header><div><span className="eyebrow">STORY TOOLS</span><h2>剧情工具</h2><p>线程、伏笔、选项和剧本会注入下一轮提示词。</p></div><button className="icon-button" onClick={onClose}><X size={18} /></button></header>
      <div className="story-grid">
        <section><header><ListChecks size={16} /><h3>剧情线程</h3><button onClick={() => setStory({ ...story, threads: [...story.threads, { id: id(), title: '', status: '进行中', note: '', next: '' }] })}><Plus size={14} />添加</button></header>
          {story.threads.map((thread, index) => <article key={thread.id}><div className="story-row"><input value={thread.title} placeholder="线程标题" onChange={(event) => setStory({ ...story, threads: story.threads.map((item, i) => i === index ? { ...item, title: event.target.value } : item) })} /><select value={thread.status} onChange={(event) => setStory({ ...story, threads: story.threads.map((item, i) => i === index ? { ...item, status: event.target.value } : item) })}><option>进行中</option><option>已解决</option><option>暂停</option><option>失败</option></select><button onClick={() => setStory({ ...story, threads: story.threads.filter((_, i) => i !== index) })}><Trash2 size={13} /></button></div><input value={thread.note} placeholder="现状 / 关系" onChange={(event) => setStory({ ...story, threads: story.threads.map((item, i) => i === index ? { ...item, note: event.target.value } : item) })} /><input value={thread.next} placeholder="下一步 / 未完成动作" onChange={(event) => setStory({ ...story, threads: story.threads.map((item, i) => i === index ? { ...item, next: event.target.value } : item) })} /></article>)}
        </section>
        <section><header><Lightbulb size={16} /><h3>伏笔与线索</h3><button onClick={() => setStory({ ...story, clues: [...story.clues, { id: id(), title: '', detail: '', state: '未揭示' }] })}><Plus size={14} />添加</button></header>
          {story.clues.map((clue, index) => <article key={clue.id}><div className="story-row"><input value={clue.title} placeholder="线索" onChange={(event) => setStory({ ...story, clues: story.clues.map((item, i) => i === index ? { ...item, title: event.target.value } : item) })} /><select value={clue.state} onChange={(event) => setStory({ ...story, clues: story.clues.map((item, i) => i === index ? { ...item, state: event.target.value } : item) })}><option>未揭示</option><option>已提示</option><option>已揭示</option><option>已回收</option></select><button onClick={() => setStory({ ...story, clues: story.clues.filter((_, i) => i !== index) })}><Trash2 size={13} /></button></div><textarea rows={2} value={clue.detail} placeholder="细节 / 出现位置" onChange={(event) => setStory({ ...story, clues: story.clues.map((item, i) => i === index ? { ...item, detail: event.target.value } : item) })} /></article>)}
        </section>
        <section><header><ListChecks size={16} /><h3>可选行动</h3></header><textarea rows={7} value={story.options.join('\n')} onChange={(event) => setStory({ ...story, options: event.target.value.split('\n').filter((line) => line.trim()) })} placeholder="每行一个选项，生成时会作为氛围参考，不强迫玩家选择。" /></section>
        <section><header><Clapperboard size={16} /><h3>剧本</h3></header><div className="story-row"><input value={story.script?.name ?? ''} placeholder="剧本名" onChange={(event) => setStory({ ...story, script: { ...(story.script ?? { name: '', text: '', progress: 0 }), name: event.target.value } })} /><label className="story-progress">进度<input type="range" min={0} max={100} step={1} value={story.script?.progress ?? 0} onChange={(event) => setStory({ ...story, script: { ...(story.script ?? { name: '', text: '', progress: 0 }), progress: Number(event.target.value) } })} /><output>{story.script?.progress ?? 0}%</output></label></div><textarea rows={10} value={story.script?.text ?? ''} placeholder="当前进度附近的剧本原文；生成时只作方向参考，不照抄。" onChange={(event) => setStory({ ...story, script: { name: story.script?.name ?? '', text: event.target.value, progress: story.script?.progress ?? 0 } })} /></section>
      </div>
      <footer><span className="muted">这些内容保存在本对话，不参与导出 JSONL；可在任意时候清空。</span><div><button onClick={() => setStory(empty)}>清空</button><button className="primary" disabled={busy} onClick={() => void save()}>{busy ? <LoaderCircle size={15} className="spin" /> : <Save size={15} />}保存剧情工具</button></div></footer>
    </section>
  </div>;
}
