import { useEffect, useState } from 'react';
import { BookOpen, Database, Dices, Download, GitBranch, Images, Search, Settings2, Sparkles, X } from './icons';
import { Inspector } from './Inspector';
import { Select } from './Select';
import { api } from '../lib/api';
import type { CharacterCard, ChatSummary, GenerationEvent, Message, ModelProfile, PluginContributionBundle, PluginSlotAction } from '../types';

export type StageTab = 'session' | 'state' | 'director' | 'turn';

interface Props {
  open: boolean;
  initialTab?: StageTab;
  chat: ChatSummary | null;
  card: CharacterCard | null;
  messages: Message[];
  generation: GenerationEvent | null;
  profiles: ModelProfile[];
  profileId: string;
  onProfileChange: (id: string) => void;
  memoryOptions: string[];
  onSaveVariables: (messageId: number, variables: string | null) => Promise<void>;
  onOpenCardStudio: () => void;
  onOpenWorldbooks: () => void;
  onOpenStory: () => void;
  onOpenDice: () => void;
  onOpenSearch: () => void;
  onOpenGallery: () => void;
  onOpenPlugins: () => void;
  onOpenSettings: () => void;
  onFork: () => void;
  onExportChat: () => void;
  onExportNovel: () => void;
  onCardUpdated: () => Promise<void>;
  onDiceOutcome: (text: string) => void;
  onFillDraft: (text: string) => void;
  onClose: () => void;
  notify: (message: string) => void;
}

export function StageDrawer(props: Props) {
  const [tab, setTab] = useState<StageTab>(props.initialTab ?? 'session');
  const [turnSub, setTurnSub] = useState<'prompt' | 'run'>('prompt');
  const [contribs, setContribs] = useState<PluginContributionBundle[]>([]);

  useEffect(() => {
    if (props.open && props.initialTab) {
      setTab(props.initialTab);
    }
  }, [props.open, props.initialTab]);

  useEffect(() => {
    if (!props.open || typeof api.listPluginContributions !== 'function') return;
    let alive = true;
    void api.listPluginContributions()
      .then((list) => { if (alive) setContribs(Array.isArray(list) ? list : []); })
      .catch(() => { if (alive) setContribs([]); });
    return () => { alive = false; };
  }, [props.open, props.chat?.id]);

  if (!props.open || !props.chat) return null;

  const sessionPluginGroups = contribs.filter(
    (b) => !b.disabledSlots.includes('sessionActions') && b.contributes.sessionActions.length > 0,
  );

  const runSessionAction = async (bundle: PluginContributionBundle, action: PluginSlotAction) => {
    if (action.panel) {
      props.onClose();
      props.onOpenPlugins();
      return;
    }
    if (action.effect) {
      if (action.effect.type === 'insert' && action.effect.text) {
        props.onFillDraft(action.effect.text);
        props.onClose();
        return;
      }
      if (action.effect.type === 'toast' && action.effect.text) {
        props.notify(`${bundle.pluginName}：${action.effect.text}`);
        return;
      }
      if (action.effect.type === 'copy' && action.effect.text) {
        void navigator.clipboard?.writeText(action.effect.text);
        props.notify(`${bundle.pluginName}：已复制`);
        return;
      }
      if (action.effect.type === 'open') {
        props.onClose();
        props.onOpenPlugins();
        return;
      }
    }
    if (typeof api.runPluginAction !== 'function') return;
    try {
      const res = await api.runPluginAction({
        pluginId: bundle.pluginId,
        actionId: action.id,
        surface: 'session',
        chatId: props.chat?.id ?? null,
        profileId: props.profileId || undefined,
      });
      if (typeof res === 'string' && res.trim()) {
        props.notify(`${bundle.pluginName}：${res}`);
      }
    } catch (err) {
      props.notify(`${bundle.pluginName} 出错：${String(err)}`);
    }
  };

  return (
    <div className="stage-drawer-backdrop" onMouseDown={(e) => { if (e.target === e.currentTarget) props.onClose(); }}>
      <aside className="stage-drawer" role="dialog" aria-modal="true" aria-label="舞台">
        <header className="stage-drawer-head">
          <strong>舞台 · {props.card?.name || props.chat.title}</strong>
          <button type="button" className="icon-button" aria-label="关闭舞台" onClick={props.onClose}>
            <X size={18} />
          </button>
        </header>

        <nav className="stage-drawer-tabs" role="tablist">
          {([
            ['session', '本局'],
            ['state', '状态'],
            ['director', '导演'],
            ['turn', '本回合'],
          ] as Array<[StageTab, string]>).map(([id, label]) => (
            <button
              key={id}
              type="button"
              role="tab"
              aria-selected={tab === id}
              className={tab === id ? 'active' : ''}
              onClick={() => setTab(id)}
            >
              {label}
            </button>
          ))}
        </nav>

        <div className="stage-drawer-body">
          {tab === 'session' && (
            <div className="stage-section-list">
              <div className="stage-block">
                <label className="stage-label">
                  <span>当前模型</span>
                  <Select
                    ariaLabel="当前模型"
                    value={props.profileId}
                    onChange={props.onProfileChange}
                    options={props.profiles.map((p) => ({ value: p.id, label: p.name || p.model }))}
                  />
                </label>
              </div>

              <div className="stage-action-grid">
                <button type="button" className="secondary" onClick={() => { props.onClose(); props.onOpenSearch(); }}><Search size={14} />搜索正文</button>
                <button type="button" className="secondary" onClick={() => { props.onClose(); props.onOpenGallery(); }}><Images size={14} />插图库</button>
                <button type="button" className="secondary" onClick={() => { props.onClose(); props.onOpenCardStudio(); }}><Settings2 size={14} />卡级设置</button>
                <button type="button" className="secondary" onClick={() => { props.onClose(); props.onOpenWorldbooks(); }}><BookOpen size={14} />世界书</button>
                <button type="button" className="secondary" onClick={() => { props.onClose(); props.onFork(); }}><GitBranch size={14} />创建分支</button>
                <button type="button" className="secondary" onClick={() => { props.onClose(); props.onExportChat(); }}><Download size={14} />导出 JSONL</button>
                <button type="button" className="secondary" onClick={() => { props.onClose(); props.onExportNovel(); }}><BookOpen size={14} />导出 EPUB</button>
                <button type="button" className="secondary" onClick={() => { props.onClose(); props.onOpenSettings(); }}><Settings2 size={14} />全局设置</button>
              </div>

              {sessionPluginGroups.length > 0 && (
                <div className="stage-block">
                  <small className="muted">插件操作</small>
                  {sessionPluginGroups.map((bundle) => (
                    <div key={bundle.pluginId} className="stage-plugin-group">
                      <span className="muted small">{bundle.pluginName}</span>
                      <div className="button-row">
                        {bundle.contributes.sessionActions.map((act) => (
                          <button
                            key={act.id}
                            type="button"
                            className="secondary"
                            onClick={() => void runSessionAction(bundle, act)}
                          >
                            {act.label}
                          </button>
                        ))}
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}

          {tab === 'state' && (
            <Inspector
              chat={props.chat}
              card={props.card}
              messages={props.messages}
              generation={props.generation}
              profileId={props.profileId}
              onSaveVariables={props.onSaveVariables}
              onOpenCardStudio={() => { props.onClose(); props.onOpenCardStudio(); }}
              onOpenWorldbooks={() => { props.onClose(); props.onOpenWorldbooks(); }}
              onCardUpdated={props.onCardUpdated}
              onDiceOutcome={props.onDiceOutcome}
            />
          )}

          {tab === 'director' && (
            <div className="stage-section-list">
              <div className="stage-action-grid">
                <button type="button" className="secondary" onClick={() => { props.onClose(); props.onOpenStory(); }}>
                  <Sparkles size={14} />剧情线程与伏笔
                </button>
                <button type="button" className="secondary" onClick={() => { props.onClose(); props.onOpenDice(); }}>
                  <Dices size={14} />骰子与检定
                </button>
                <button type="button" className="secondary" onClick={() => { props.onClose(); props.onOpenPlugins(); }}>
                  <Database size={14} />插件面板
                </button>
              </div>
              {props.memoryOptions.length > 0 && (
                <div className="stage-block">
                  <small className="muted">本轮候选行动（点击填入输入框）</small>
                  <div className="stage-options-list">
                    {props.memoryOptions.map((opt, idx) => (
                      <button
                        key={idx}
                        type="button"
                        className="secondary"
                        style={{ textAlign: 'left', justifyContent: 'flex-start' }}
                        onClick={() => { props.onFillDraft(opt); props.onClose(); }}
                      >
                        {opt}
                      </button>
                    ))}
                  </div>
                </div>
              )}
            </div>
          )}

          {tab === 'turn' && (
            <div className="stage-section-list">
              <div className="segmented-control">
                <button type="button" className={turnSub === 'prompt' ? 'active' : ''} onClick={() => setTurnSub('prompt')}>实际提示词</button>
                <button type="button" className={turnSub === 'run' ? 'active' : ''} onClick={() => setTurnSub('run')}>运行与消耗</button>
              </div>
              <Inspector
                dialogView={turnSub}
                onCloseDialog={props.onClose}
                chat={props.chat}
                card={props.card}
                messages={props.messages}
                generation={props.generation}
                profileId={props.profileId}
                onSaveVariables={props.onSaveVariables}
                onOpenCardStudio={() => { props.onClose(); props.onOpenCardStudio(); }}
                onOpenWorldbooks={() => { props.onClose(); props.onOpenWorldbooks(); }}
                onCardUpdated={props.onCardUpdated}
                onDiceOutcome={props.onDiceOutcome}
              />
            </div>
          )}
        </div>
      </aside>
    </div>
  );
}
