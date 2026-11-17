import { useEffect, useRef, useState } from 'react';
import { getCurrentWindow } from '@tauri-apps/api/window';
import {
  BookOpen, Check, ChevronDown, Clapperboard, Dices, Download, FileText, GitBranch,
  Images, Maximize2, Minimize2, Minus, Search, Settings2, SlidersHorizontal, Square, Type, X,
} from './icons';
import type { CharacterCard, ChatSummary, ModelProfile } from '../types';

interface Props {
  chat: ChatSummary | null;
  card: CharacterCard | null;
  profiles: ModelProfile[];
  profileId: string;
  onProfileChange: (id: string) => void;
  reading: { fontSize: number; lineHeight: number };
  onReadingChange: (next: { fontSize: number; lineHeight: number }) => void;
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
  onFork: () => void;
  onExport: () => void;
  onExportNovel: () => void;
}

/** 全宽全局顶栏：左侧品牌、中间当前卡/对话、右侧模型与低频工具。 */
export function TopBar(props: Props) {
  const [modelOpen, setModelOpen] = useState(false);
  const [readingOpen, setReadingOpen] = useState(false);
  const [moreOpen, setMoreOpen] = useState(false);
  const [modelQuery, setModelQuery] = useState('');
  const modelRef = useRef<HTMLDivElement>(null);
  const readingRef = useRef<HTMLDivElement>(null);
  const moreRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const onPointer = (event: MouseEvent) => {
      if (modelOpen && !modelRef.current?.contains(event.target as Node)) setModelOpen(false);
      if (readingOpen && !readingRef.current?.contains(event.target as Node)) setReadingOpen(false);
      if (moreOpen && !moreRef.current?.contains(event.target as Node)) setMoreOpen(false);
    };
    document.addEventListener('mousedown', onPointer);
    return () => document.removeEventListener('mousedown', onPointer);
  }, [modelOpen, readingOpen, moreOpen]);

  const closeMenus = () => { setModelOpen(false); setReadingOpen(false); setMoreOpen(false); };
  const currentProfile = props.profiles.find((profile) => profile.id === props.profileId) ?? null;
  const filteredProfiles = props.profiles.filter((profile) => `${profile.name} ${profile.serviceName ?? ''} ${profile.model}`.toLowerCase().includes(modelQuery.trim().toLowerCase()));
  const hasChat = Boolean(props.chat);
  const ImmersedIcon = props.immersed ? Minimize2 : Maximize2;

  return <header className="app-topbar" data-tauri-drag-region>
    <div className="topbar-brand" data-tauri-drag-region>
      <span className="brand-mark">G</span>
      <div><strong>GoRP</strong><small>桌面写作台</small></div>
    </div>
    <div className="topbar-context" data-tauri-drag-region>
      <strong>{props.chat?.title ?? (props.card ? `${props.card.name} · 选择对话` : '选择角色卡开始')}</strong>
      <span>{props.card ? `${props.card.name}${props.chat ? ` · ${props.chat.floors} 楼` : ''}` : '未选择对话'}</span>
    </div>
    <div className="topbar-actions">
      <div className="model-anchor topbar-model" ref={modelRef}>
        <button className="model-trigger" title="生成模型" onClick={() => { setModelOpen((value) => !value); setModelQuery(''); setReadingOpen(false); setMoreOpen(false); }}>
          <span>{currentProfile?.name ?? '选择模型'}</span><ChevronDown size={14} />
        </button>
        {modelOpen && <section className="model-popover topbar-popover">
          <header><strong>选择生成模型</strong><small>正文、填表、审稿共用这份配置</small></header>
          <input className="model-search" autoFocus value={modelQuery} placeholder="搜索模型或服务" onChange={(event) => setModelQuery(event.target.value)} />
          <div className="model-options">
            {filteredProfiles.map((profile) => <button key={profile.id} className={`model-option ${profile.id === props.profileId ? 'selected' : ''}`} onClick={() => { props.onProfileChange(profile.id); setModelOpen(false); }}>
              <span><strong>{profile.name}</strong><small>{profile.serviceName || '未分组服务'} · {profile.model}</small></span>
              {profile.id === props.profileId && <Check size={15} />}
            </button>)}
            {filteredProfiles.length === 0 && <p className="model-empty">没有匹配的模型，去设置里添加。</p>}
          </div>
          <footer><button className="secondary" onClick={() => { closeMenus(); props.onOpenSettings(); }}><Settings2 size={13} />管理模型与 Key</button></footer>
        </section>}
      </div>
      <div className="reading-anchor" ref={readingRef}>
        <button className={`icon-button ${readingOpen ? 'active' : ''}`} title="阅读排版" aria-label="阅读排版" onClick={() => { setReadingOpen((value) => !value); setModelOpen(false); setMoreOpen(false); }}><Type size={17} /></button>
        {readingOpen && <section className="reading-popover topbar-popover">
          <header><div><strong>阅读排版</strong><small>调整会立即应用，并写回通用设置</small></div><button className="icon-button" onClick={() => setReadingOpen(false)} aria-label="关闭阅读排版"><X size={14} /></button></header>
          <label className="reading-slider"><span>正文字号<em>{props.reading.fontSize}px</em></span><input type="range" min={12} max={24} step={1} value={props.reading.fontSize} onChange={(event) => props.onReadingChange({ ...props.reading, fontSize: Number(event.target.value) })} /></label>
          <label className="reading-slider"><span>行高<em>{props.reading.lineHeight.toFixed(1)}</em></span><input type="range" min={1.2} max={2.4} step={0.1} value={props.reading.lineHeight} onChange={(event) => props.onReadingChange({ ...props.reading, lineHeight: Number(event.target.value) })} /></label>
          <p className="reading-preview" style={{ fontSize: `${props.reading.fontSize}px`, lineHeight: props.reading.lineHeight }}>她把传单翻了个面，纸背面用铅笔画着草稿：一张桌子，四把椅子，桌上摆着笔和纸。</p>
          <footer><button className="secondary" onClick={() => props.onReadingChange({ fontSize: 16, lineHeight: 1.75 })}>恢复默认</button><button className="secondary" onClick={() => props.onReadingChange({ ...props.reading, fontSize: Math.min(24, props.reading.fontSize + 1) })}>A+</button><button className="secondary" onClick={() => props.onReadingChange({ ...props.reading, fontSize: Math.max(12, props.reading.fontSize - 1) })}>A−</button></footer>
        </section>}
      </div>
      <div className="topbar-more" ref={moreRef}>
        <button className={`icon-button ${moreOpen ? 'active' : ''}`} title="更多工具" aria-label="更多工具" onClick={() => { setMoreOpen((value) => !value); setModelOpen(false); setReadingOpen(false); }}><SlidersHorizontal size={17} /></button>
        {moreOpen && <section className="topbar-menu">
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onToggleSearch(); }} disabled={!hasChat}><Search size={15} /><span>搜索楼层</span><small>正文关键词</small></button>
          <button className={`topbar-menu-item ${props.galleryOpen ? 'active' : ''}`} onClick={() => { closeMenus(); props.onToggleGallery(); }} disabled={!hasChat}><Images size={15} /><span>插图库</span><small>本对话</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onOpenWorkbench(); }} disabled={!props.card}><BookOpen size={15} /><span>角色卡工作台</span><small>初始化与验收</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onOpenStory(); }} disabled={!hasChat}><Clapperboard size={15} /><span>剧情工具</span><small>分镜与梗概</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onOpenDice(); }} disabled={!hasChat}><Dices size={15} /><span>骰盘</span><small>检定记录</small></button>
          <div className="topbar-menu-sep" />
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onToggleImmersed(); }}><ImmersedIcon size={15} /><span>{props.immersed ? '退出阅读模式' : '阅读模式'}</span><small>隐藏左右栏</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onFork(); }} disabled={!hasChat}><GitBranch size={15} /><span>创建分支</span><small>复制楼层</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onExport(); }} disabled={!hasChat}><Download size={15} /><span>导出 JSONL</span><small>完整对话</small></button>
          <button className="topbar-menu-item" onClick={() => { closeMenus(); props.onExportNovel(); }} disabled={!hasChat}><FileText size={15} /><span>导出小说 EPUB</span><small>按楼层成章</small></button>
        </section>}
      </div>
      <button className="icon-button" title="设置与 API Key" aria-label="设置与 API Key" onClick={() => { closeMenus(); props.onOpenSettings(); }}><Settings2 size={18} /></button>
      <div className="topbar-window-controls">
        <button className="topbar-window-btn" title="最小化" aria-label="最小化" onClick={() => void getCurrentWindow().minimize()}><Minus size={14} /></button>
        <button className="topbar-window-btn" title="最大化" aria-label="最大化" onClick={() => void getCurrentWindow().toggleMaximize()}><Square size={12} /></button>
        <button className="topbar-window-btn close" title="关闭" aria-label="关闭" onClick={() => void getCurrentWindow().close()}><X size={14} /></button>
      </div>
    </div>
  </header>;
}
