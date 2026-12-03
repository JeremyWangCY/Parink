import { useEffect, useMemo, useRef, useState } from 'react';
import { getCurrentWindow } from '@tauri-apps/api/window';
import {
  Activity, BookOpen, Check, ChevronDown, Clapperboard, Copy, Dices, Download, FileText, GitBranch,
  Images, Maximize2, Minimize2, Minus, Plug, Search, Settings2, SlidersHorizontal, Square, Type, X,
} from './icons';
import type { CharacterCard, ChatSummary, ModelProfile } from '../types';
import { Switch } from './Switch';
import { SliderField } from './SliderField';
import { isSubmitEnter } from '../lib/ime';
import { uia, UIA_IDS } from '../lib/uia';

interface Props {
  /** 当前侧栏分区；主区跟着分区换时顶栏标题必须一起换（走查 P1-1）。 */
  zone?: 'chats' | 'cards' | 'bench' | 'books';
  chat: ChatSummary | null;
  card: CharacterCard | null;
  profiles: ModelProfile[];
  profileId: string;
  onProfileChange: (id: string) => void;
  reading: { fontSize: number; lineHeight: number; serif?: boolean };
  onReadingChange: (next: { fontSize: number; lineHeight: number; serif?: boolean }) => void;
  immersed: boolean;
  onToggleImmersed: () => void;
  onOpenSettings: () => void;
  galleryOpen: boolean;
  onToggleGallery: () => void;
  searchOpen: boolean;
  onToggleSearch: () => void;
  onOpenWorkbench: () => void;
  onOpenStory: () => void;
  onOpenDice: () => void;
  hasUiPlugins?: boolean;
  onOpenPlugins?: () => void;
  onOpenCardSettings?: () => void;
  onOpenPromptView?: () => void;
  onOpenRunView?: () => void;
  onFork: () => void;
  onExport: () => void;
  onExportNovel: () => void;
}

type ContextProps = Pick<Props, 'zone' | 'chat' | 'card'>;

/** 主标题只放名词（分区名 / 会话名 / 角色名），动作提示不进标题（走查 P1-5）。 */
function contextTitle({ zone, chat, card }: ContextProps): string {
  if (zone === 'bench') return '工作台';
  if (zone === 'books') return '世界书';
  if (chat) return chat.title;
  if (card) return card.name;
  return zone === 'cards' ? '角色卡' : '对话';
}

/** 第二行只放状态（角色 · 楼层），不放动词短语。 */
function contextSubtitle({ zone, chat, card }: ContextProps): string {
  if (zone === 'bench') return card ? card.name : '初始化与验收';
  if (zone === 'books') return '跨卡共用的设定资料';
  if (card && chat) return `${card.name} · ${chat.floors} 楼`;
  return card ? '未选择对话' : '未选择角色卡';
}

/** 全宽全局顶栏：左侧品牌、中间当前卡/对话、右侧模型与低频工具。 */
export function TopBar(props: Props) {
  const [modelOpen, setModelOpen] = useState(false);
  const [readingOpen, setReadingOpen] = useState(false);
  const [moreOpen, setMoreOpen] = useState(false);
  const [maximized, setMaximized] = useState(false);
  const [modelQuery, setModelQuery] = useState('');
  const [modelActiveIndex, setModelActiveIndex] = useState(0);
  const modelRef = useRef<HTMLDivElement>(null);
  const modelTriggerRef = useRef<HTMLButtonElement>(null);
  const readingRef = useRef<HTMLDivElement>(null);
  const readingTriggerRef = useRef<HTMLButtonElement>(null);
  const moreRef = useRef<HTMLDivElement>(null);
  const moreTriggerRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    let disposed = false;
    let unlisten: (() => void) | undefined;
    try {
      const win = getCurrentWindow();
      const syncMaximized = () => {
        if (typeof win.isMaximized !== 'function') return;
        void win.isMaximized().then((next) => {
          if (!disposed) setMaximized(Boolean(next));
        }).catch(() => undefined);
      };
      syncMaximized();
      if (typeof win.onResized === 'function') {
        void win.onResized(syncMaximized).then((dispose) => {
          if (disposed) dispose();
          else unlisten = dispose;
        }).catch(() => undefined);
      }
    } catch {
      // 浏览器预览或单测下忽略 Tauri 窗口状态查询
    }
    return () => {
      disposed = true;
      unlisten?.();
    };
  }, []);

  const toggleWindowMaximize = () => {
    try {
      const win = getCurrentWindow();
      void Promise.resolve(win.toggleMaximize()).then(() => {
        if (typeof win.isMaximized === 'function') {
          return win.isMaximized().then((next) => setMaximized(Boolean(next)));
        }
        setMaximized((prev) => !prev);
      }).catch(() => undefined);
    } catch {
      setMaximized((prev) => !prev);
    }
  };

  useEffect(() => {
    const onPointer = (event: MouseEvent) => {
      if (modelOpen && !modelRef.current?.contains(event.target as Node)) setModelOpen(false);
      if (readingOpen && !readingRef.current?.contains(event.target as Node)) setReadingOpen(false);
      if (moreOpen && !moreRef.current?.contains(event.target as Node)) setMoreOpen(false);
    };
    const onKey = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      if (modelOpen) { event.preventDefault(); event.stopPropagation(); setModelOpen(false); modelTriggerRef.current?.focus(); }
      else if (readingOpen) { event.preventDefault(); event.stopPropagation(); setReadingOpen(false); readingTriggerRef.current?.focus(); }
      else if (moreOpen) { event.preventDefault(); event.stopPropagation(); setMoreOpen(false); moreTriggerRef.current?.focus(); }
    };
    document.addEventListener('mousedown', onPointer);
    window.addEventListener('keydown', onKey, true);
    return () => {
      document.removeEventListener('mousedown', onPointer);
      window.removeEventListener('keydown', onKey, true);
    };
  }, [modelOpen, readingOpen, moreOpen]);

  const closeMenus = () => { setModelOpen(false); setReadingOpen(false); setMoreOpen(false); };
  const currentProfile = props.profiles.find((profile) => profile.id === props.profileId) ?? null;
  const filteredProfiles = useMemo(
    () => props.profiles.filter((profile) => `${profile.name} ${profile.serviceName ?? ''} ${profile.model}`.toLowerCase().includes(modelQuery.trim().toLowerCase())),
    [props.profiles, modelQuery],
  );
  useEffect(() => {
    const selectedIdx = filteredProfiles.findIndex((profile) => profile.id === props.profileId);
    setModelActiveIndex(selectedIdx >= 0 ? selectedIdx : 0);
  }, [modelOpen, props.profileId, filteredProfiles]);
  const hasChat = Boolean(props.chat);
  const ImmersedIcon = props.immersed ? Minimize2 : Maximize2;

  return <header className="app-topbar" {...uia(UIA_IDS.topbar.root, '顶栏')} data-tauri-drag-region>
    <div className="topbar-brand" {...uia(UIA_IDS.topbar.brand)} data-tauri-drag-region>
      <span className="brand-mark">P</span>
      <div><strong>Parink</strong><small>桌面写作台</small></div>
    </div>
    <div className="topbar-context" {...uia(UIA_IDS.topbar.context)} data-tauri-drag-region>
      <strong>{contextTitle(props)}</strong>
      <span>{contextSubtitle(props)}</span>
    </div>
    <div className="topbar-actions">
      <div className="model-anchor topbar-model" ref={modelRef}>
        <button ref={modelTriggerRef} className="model-trigger" {...uia(UIA_IDS.topbar.modelTrigger, '生成模型')} aria-haspopup="dialog" aria-expanded={modelOpen} title="生成模型" onClick={() => { setModelOpen((value) => !value); setModelQuery(''); setReadingOpen(false); setMoreOpen(false); }}>
          <span>{currentProfile?.name ?? '选择模型'}</span><ChevronDown size={14} />
        </button>
        {modelOpen && <section className="model-popover topbar-popover" role="dialog" {...uia(UIA_IDS.topbar.modelPopover, '选择生成模型')} onKeyDown={(event) => {
          if (filteredProfiles.length === 0) return;
          if (event.key === 'ArrowDown') { event.preventDefault(); setModelActiveIndex((i) => (i + 1) % filteredProfiles.length); }
          else if (event.key === 'ArrowUp') { event.preventDefault(); setModelActiveIndex((i) => (i - 1 + filteredProfiles.length) % filteredProfiles.length); }
          else if (isSubmitEnter(event) && (event.target as HTMLElement)?.tagName === 'INPUT') {
            const chosen = filteredProfiles[modelActiveIndex];
            if (chosen) { event.preventDefault(); props.onProfileChange(chosen.id); setModelOpen(false); modelTriggerRef.current?.focus(); }
          }
        }}>
          <header><strong>选择生成模型</strong><small>正文、填表与审稿共用当前模型配置</small></header>
          <input className="model-search" autoFocus value={modelQuery} placeholder="搜索模型或服务" {...uia(UIA_IDS.topbar.modelSearch, '搜索模型或服务')} onChange={(event) => setModelQuery(event.target.value)} />
          <div className="model-options" role="listbox" aria-label="生成模型列表">
            {filteredProfiles.map((profile, idx) => <button key={profile.id} role="option" aria-selected={profile.id === props.profileId} className={`model-option ${profile.id === props.profileId ? 'selected' : ''} ${idx === modelActiveIndex ? 'active' : ''}`} onClick={() => { props.onProfileChange(profile.id); setModelOpen(false); modelTriggerRef.current?.focus(); }}>
              <span><strong>{profile.name}</strong><small>{profile.serviceName || '未分组服务'} · {profile.model}</small></span>
              {profile.id === props.profileId && <Check size={15} />}
            </button>)}
            {filteredProfiles.length === 0 && <p className="model-empty">无匹配模型，请在设置中心添加。</p>}
          </div>
          <footer><button className="secondary" onClick={() => { closeMenus(); props.onOpenSettings(); }}><Settings2 size={13} />管理模型与 Key</button></footer>
        </section>}
      </div>
      <div className="reading-anchor" ref={readingRef}>
        <button ref={readingTriggerRef} className={`icon-button ${readingOpen ? 'active' : ''}`} title="阅读排版" {...uia(UIA_IDS.topbar.readingTrigger, '阅读排版')} aria-expanded={readingOpen} onClick={() => { setReadingOpen((value) => !value); setModelOpen(false); setMoreOpen(false); }}><Type size={16} /></button>
        {readingOpen && <section className="reading-popover topbar-popover" {...uia(UIA_IDS.topbar.readingPopover, '阅读排版面板')}>
          <header><div><strong>阅读排版</strong><small>即时生效并同步至通用设置</small></div><button className="icon-button" onClick={() => setReadingOpen(false)} aria-label="关闭阅读排版"><X size={14} /></button></header>
          <div className="reading-slider"><SliderField label="正文字号" min={12} max={24} step={1} value={props.reading.fontSize} displayValue={`${props.reading.fontSize}px`} minLabel="12px" maxLabel="24px" onChange={(fontSize) => props.onReadingChange({ ...props.reading, fontSize })} /></div>
          <div className="reading-slider"><SliderField label="行高" min={1.2} max={2.4} step={0.1} value={props.reading.lineHeight} displayValue={props.reading.lineHeight.toFixed(1)} minLabel="1.2" maxLabel="2.4" onChange={(lineHeight) => props.onReadingChange({ ...props.reading, lineHeight })} /></div>
          <label className="switch-row"><strong>宋体排版</strong><Switch label="宋体排版" checked={Boolean(props.reading.serif)} onChange={(serif) => props.onReadingChange({ ...props.reading, serif })} /></label>
          <p className="reading-preview" style={{ fontSize: `${props.reading.fontSize}px`, lineHeight: props.reading.lineHeight, fontFamily: props.reading.serif ? '"Noto Serif SC", "Source Han Serif SC", "Songti SC", SimSun, serif' : undefined }}>她把传单翻了个面，纸背面用铅笔画着草稿：一张桌子，四把椅子，桌上摆着笔和纸。</p>
          <footer><button className="secondary" onClick={() => props.onReadingChange({ fontSize: 16, lineHeight: 1.7, serif: false })}>恢复默认</button><button className="secondary" onClick={() => props.onReadingChange({ ...props.reading, fontSize: Math.min(24, props.reading.fontSize + 1) })}>A+</button><button className="secondary" onClick={() => props.onReadingChange({ ...props.reading, fontSize: Math.max(12, props.reading.fontSize - 1) })}>A−</button></footer>
        </section>}
      </div>
      <div className="topbar-more" ref={moreRef}>
        <button ref={moreTriggerRef} className={`icon-button ${moreOpen ? 'active' : ''}`} title="更多工具" {...uia(UIA_IDS.topbar.moreTrigger, '更多工具')} aria-expanded={moreOpen} onClick={() => { setMoreOpen((value) => !value); setModelOpen(false); setReadingOpen(false); }}><SlidersHorizontal size={16} /></button>
        {moreOpen && <section className="topbar-menu" {...uia(UIA_IDS.topbar.moreMenu, '更多工具菜单')}>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onToggleSearch(); }} disabled={!hasChat}><Search size={15} /><span>搜索楼层</span><small>正文关键词</small></button>
          <button className={`topbar-menu-item ${props.galleryOpen ? 'active' : ''}`} onClick={() => { closeMenus(); props.onToggleGallery(); }} disabled={!hasChat}><Images size={15} /><span>插图库</span><small>本对话</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onOpenWorkbench(); }} disabled={!props.card}><BookOpen size={15} /><span>角色卡工作台</span><small>初始化与验收</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onOpenStory(); }} disabled={!hasChat}><Clapperboard size={15} /><span>剧情工具</span><small>分镜与梗概</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onOpenDice(); }} disabled={!hasChat}><Dices size={15} /><span>骰盘</span><small>检定记录</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onOpenPlugins?.(); }} disabled={!hasChat || !props.hasUiPlugins}><Plug size={15} /><span>插件面板</span><small>交互扩展</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onOpenCardSettings?.(); }} disabled={!props.card}><BookOpen size={15} /><span>卡片设置</span><small>篇幅与人称</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onOpenPromptView?.(); }} disabled={!hasChat}><FileText size={15} /><span>最终提示词</span><small>完整上下文</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onOpenRunView?.(); }} disabled={!hasChat}><Activity size={15} /><span>运行与用量</span><small>阶段耗时</small></button>
          <div className="topbar-menu-sep" />
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onToggleImmersed(); }}><ImmersedIcon size={15} /><span>{props.immersed ? '退出阅读模式' : '阅读模式'}</span><small>隐藏左右栏</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onFork(); }} disabled={!hasChat}><GitBranch size={15} /><span>创建分支</span><small>复制楼层</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onExport(); }} disabled={!hasChat}><Download size={15} /><span>导出 JSONL</span><small>完整对话</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onExportNovel(); }} disabled={!hasChat}><FileText size={15} /><span>导出小说 EPUB</span><small>按楼层成章</small></button>
        </section>}
      </div>
      <button className="icon-button" title="设置与 API Key" {...uia(UIA_IDS.topbar.settings, '设置与 API Key')} onClick={() => { closeMenus(); props.onOpenSettings(); }}><Settings2 size={16} /></button>
      <div className="topbar-window-controls">
        <button className="topbar-window-btn" title="最小化" {...uia(UIA_IDS.topbar.winMinimize, '最小化')} onClick={() => void getCurrentWindow().minimize()}><Minus size={14} /></button>
        <button className="topbar-window-btn" title={maximized ? '还原' : '最大化'} {...uia(UIA_IDS.topbar.winMaximize, maximized ? '还原' : '最大化')} onClick={toggleWindowMaximize}>{maximized ? <Copy size={14} /> : <Square size={14} />}</button>
        <button className="topbar-window-btn close" title="关闭" {...uia(UIA_IDS.topbar.winClose, '关闭')} onClick={() => void getCurrentWindow().close()}><X size={14} /></button>
      </div>
    </div>
  </header>;
}
