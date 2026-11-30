import type { MutableRefObject, RefObject } from 'react';
import {
  Check, ChevronLeft, ChevronRight, GitBranch, ImagePlus, LoaderCircle,
  MoreHorizontal, Pencil, PenLine, RotateCcw, Search, Trash2, Volume2,
} from '../icons';
import { swipeCount } from '../../lib/generation';
import { evaluateSwipeGesture } from '../../lib/swipeGuard';
import type { CharacterCard, Illustration, Message, PluginContributionBundle, PluginSlotAction } from '../../types';
import { MessageContent } from '../MessageContent';
import { IllustrationStrip } from './IllustrationPanels';

export interface MessageItemProps {
  message: Message;
  messageIndex: number;
  chatId: string;
  card: CharacterCard;
  profileId: string;
  latestSeq?: number;
  content: string;
  rendered?: string;
  displayRegexScripts: Record<string, unknown>[] | null;
  frameData: Record<string, unknown> | null;
  inlineCandidates: Illustration[];
  stripRecords: Illustration[];
  hasAnyIllustration: boolean;
  isLastMessage: boolean;
  isLastAssistant: boolean;
  isMobile: boolean;
  busy: boolean;
  editing: boolean;
  editDraft: string;
  recomputing: boolean;
  illustrating: boolean;
  speaking: boolean;
  menuOpen: boolean;
  canEditAndRecompute: boolean;
  canDebug: boolean;
  actionsMenuRef: RefObject<HTMLDivElement | null>;
  touchStartRef: MutableRefObject<{ x: number; y: number; messageId: number } | null>;
  lastVerticalScrollAtRef: MutableRefObject<number>;
  pluginContribs: PluginContributionBundle[];
  onEditDraftChange: (text: string) => void;
  onStartEdit: (message: Message) => void;
  onCancelEdit: () => void;
  onSaveEdit: (message: Message) => Promise<void>;
  onSaveEditAndRecompute: (message: Message) => Promise<void>;
  onToggleActionsMenu: (messageId: number) => void;
  onCloseActionsMenu: () => void;
  onSwipe: (messageId: number, index: number) => Promise<void>;
  onRegenerate: (messageId: number) => Promise<void>;
  onIllustrate: (messageId: number) => Promise<void>;
  onRedrawIllustration?: (messageId: number, id: string, prompt: string) => Promise<void>;
  onRerollIllustration?: (messageId: number, id: string) => Promise<void>;
  onDeleteIllustration: (messageId: number, id: string) => Promise<void>;
  onSelectIllustration: (messageId: number, id: string) => Promise<void>;
  onForkFrom: (seq: number) => Promise<void>;
  onReview: (messageId: number) => void;
  onDebug?: (messageId: number) => void;
  onSpeak: (message: Message) => Promise<void>;
  onDeleteAfter: (seq: number) => Promise<void>;
  onTriggerPluginAction: (bundle: PluginContributionBundle, action: PluginSlotAction, message: Message) => Promise<void>;
  onFrameSend?: (text: string, trigger: boolean) => void;
  onFrameInput?: (text: string) => void;
  onFrameTrigger?: () => void;
  onFrameSetMessage?: (index: number, text?: string, swipe?: number) => void;
  onFrameMutated?: () => void;
  notify?: (message: string) => void;
}

export function MessageItem({
  message,
  messageIndex,
  chatId,
  card,
  profileId,
  latestSeq,
  content,
  rendered,
  displayRegexScripts,
  frameData,
  inlineCandidates,
  stripRecords,
  hasAnyIllustration,
  isLastMessage,
  isLastAssistant,
  isMobile,
  busy,
  editing,
  editDraft,
  recomputing,
  illustrating,
  speaking,
  menuOpen,
  canEditAndRecompute,
  canDebug,
  actionsMenuRef,
  touchStartRef,
  lastVerticalScrollAtRef,
  pluginContribs,
  onEditDraftChange,
  onStartEdit,
  onCancelEdit,
  onSaveEdit,
  onSaveEditAndRecompute,
  onToggleActionsMenu,
  onCloseActionsMenu,
  onSwipe,
  onRegenerate,
  onIllustrate,
  onRedrawIllustration,
  onRerollIllustration,
  onDeleteIllustration,
  onSelectIllustration,
  onForkFrom,
  onReview,
  onDebug,
  onSpeak,
  onDeleteAfter,
  onTriggerPluginAction,
  onFrameSend,
  onFrameInput,
  onFrameTrigger,
  onFrameSetMessage,
  onFrameMutated,
  notify,
}: MessageItemProps) {
  const versions = swipeCount(message.swipes);
  const canSwipeGesture = isMobile && (versions > 1 || (message.role === 'assistant' && isLastAssistant)) && !busy && !editing;
  const messageActionsGroups = pluginContribs.filter(
    (b) => !b.disabledSlots.includes('messageActions') && b.contributes.messageActions.length > 0,
  );
  const turnNoteGroups = pluginContribs.filter(
    (b) => !b.disabledSlots.includes('turnNote') && b.contributes.turnNote.length > 0,
  );

  return (
    <article
      id={`message-${message.id}`}
      className={`message ${message.role}`}
      onTouchStart={canSwipeGesture ? (ev) => {
        const t = ev.touches[0];
        if (t) touchStartRef.current = { x: t.clientX, y: t.clientY, messageId: message.id };
      } : undefined}
      onTouchEnd={canSwipeGesture ? (ev) => {
        const start = touchStartRef.current;
        touchStartRef.current = null;
        const t = ev.changedTouches[0];
        if (!start || !t || start.messageId !== message.id) return;
        const dir = evaluateSwipeGesture({
          dx: t.clientX - start.x,
          dy: t.clientY - start.y,
          msSinceVerticalScroll: Date.now() - lastVerticalScrollAtRef.current,
        });
        if (dir === 'left') {
          if (message.swipeId < versions - 1) {
            void onSwipe(message.id, message.swipeId + 1);
          } else if (message.role === 'assistant' && isLastAssistant) {
            void onRegenerate(message.id);
          }
        } else if (dir === 'right' && message.swipeId > 0) {
          void onSwipe(message.id, message.swipeId - 1);
        }
      } : undefined}
    >
      <div className="message-meta">
        <span className={`role-dot ${message.role}`} />
        <strong>{message.role === 'user' ? '你' : message.role === 'opening' ? '开场' : card.name}</strong>
        <span>#{message.seq}</span>
        <time>{new Date(message.createdAt).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })}</time>
      </div>

      {editing && (
        <div className="message-editor">
          <textarea autoFocus rows={6} value={editDraft} onChange={(event) => onEditDraftChange(event.target.value)} spellCheck={false} />
          <div className="message-editor-actions">
            <button className="text-button" disabled={!editDraft.trim() || recomputing} onClick={() => void onSaveEdit(message)}><Check size={13} />保存</button>
            {canEditAndRecompute && message.role === 'assistant' && isLastMessage && (
              <button
                className="text-button"
                disabled={!editDraft.trim() || recomputing}
                title="重算最后一楼的变量与记录表（先清掉旧快照再算，避免累加）"
                onClick={() => void onSaveEditAndRecompute(message)}
              >
                {recomputing ? '重算中…' : '保存并重算状态'}
              </button>
            )}
            <button className="text-button" disabled={recomputing} onClick={onCancelEdit}>取消</button>
          </div>
        </div>
      )}

      <div className="message-content-wrap" hidden={editing}>
        <MessageContent
          card={card}
          message={message}
          maxSeq={latestSeq ?? message.seq}
          content={content}
          rendered={rendered}
          displayRegexScripts={displayRegexScripts}
          chatId={chatId}
          profileId={profileId}
          frameData={frameData}
          messageIndex={messageIndex >= 0 ? messageIndex : message.seq}
          onFrameSend={onFrameSend}
          onFrameInput={onFrameInput}
          onFrameTrigger={onFrameTrigger}
          onFrameSetMessage={onFrameSetMessage}
          onFrameMutated={onFrameMutated}
          notify={notify}
          illustrations={inlineCandidates}
          busy={busy}
          onRedrawIllustration={onRedrawIllustration}
          onRerollIllustration={onRerollIllustration}
          onDeleteIllustration={onDeleteIllustration}
        />
      </div>

      {message.role === 'assistant' && stripRecords.length > 0 && (
        <IllustrationStrip
          chatId={chatId}
          records={stripRecords}
          busy={busy}
          onRegenerate={() => onIllustrate(message.id)}
          onRedraw={onRedrawIllustration ? (id, promptText) => onRedrawIllustration(message.id, id, promptText) : undefined}
          onReroll={onRerollIllustration ? (id) => onRerollIllustration(message.id, id) : undefined}
          onDelete={(id) => onDeleteIllustration(message.id, id)}
          onSelect={(id) => onSelectIllustration(message.id, id)}
        />
      )}

      <div className="message-actions">
        {versions > 1 && (
          <div className="swipe-control">
            <button disabled={message.swipeId <= 0 || busy} onClick={() => void onSwipe(message.id, message.swipeId - 1)}><ChevronLeft size={14} /></button>
            <span>{message.swipeId + 1} / {versions}</span>
            <button disabled={message.swipeId >= versions - 1 || busy} onClick={() => void onSwipe(message.id, message.swipeId + 1)}><ChevronRight size={14} /></button>
          </div>
        )}
        {message.role === 'assistant' && isLastAssistant && (
          <button className="text-button" disabled={busy} onClick={() => void onRegenerate(message.id)}><RotateCcw size={13} />重新生成</button>
        )}
        {message.role === 'assistant' && (
          <button className="text-button" disabled={busy || illustrating} onClick={() => void onIllustrate(message.id)}>
            {illustrating ? <LoaderCircle size={13} className="spin" /> : <ImagePlus size={13} />}
            {hasAnyIllustration ? '重画' : '配图'}
          </button>
        )}
        <div className="actions-menu" ref={menuOpen ? actionsMenuRef : undefined}>
          <button className="icon-button" aria-label="更多操作" onClick={() => onToggleActionsMenu(message.id)}><MoreHorizontal size={14} /></button>
          {menuOpen && (
            <div className="actions-menu-popover">
              <button className="actions-menu-item" disabled={busy} onClick={() => { onCloseActionsMenu(); onStartEdit(message); }}><Pencil size={13} />编辑</button>
              <button className="actions-menu-item" disabled={busy} onClick={() => { onCloseActionsMenu(); void onForkFrom(message.seq); }}><GitBranch size={13} />创建分支</button>
              {message.role === 'assistant' && <button className="actions-menu-item" disabled={busy} onClick={() => { onCloseActionsMenu(); onReview(message.id); }}><PenLine size={13} />审阅</button>}
              {canDebug && message.role === 'assistant' && <button className="actions-menu-item" disabled={busy} onClick={() => { onCloseActionsMenu(); onDebug?.(message.id); }}><Search size={13} />调试</button>}
              {message.role === 'assistant' && <button className="actions-menu-item" onClick={() => { onCloseActionsMenu(); void onSpeak(message); }}><Volume2 size={13} />{speaking ? '停止' : '朗读'}</button>}
              {messageActionsGroups.map((bundle) => (
                <div key={bundle.pluginId}>
                  <div className="topbar-menu-sep" />
                  <div className="plugin-menu-group-label">{bundle.pluginName}</div>
                  {bundle.contributes.messageActions.map((act) => (
                    <button
                      key={`${bundle.pluginId}:${act.id}`}
                      className="actions-menu-item"
                      disabled={busy}
                      onClick={() => { onCloseActionsMenu(); void onTriggerPluginAction(bundle, act, message); }}
                    >
                      {act.label}
                    </button>
                  ))}
                </div>
              ))}
              <div className="topbar-menu-sep" />
              <button className="actions-menu-item danger" disabled={busy} onClick={() => { onCloseActionsMenu(); void onDeleteAfter(message.seq); }}><Trash2 size={13} />删除后续</button>
            </div>
          )}
        </div>
      </div>

      {message.role === 'assistant' && turnNoteGroups.length > 0 && (
        <div className="plugin-turn-note">
          {turnNoteGroups
            .flatMap((b) => b.contributes.turnNote.map((n) => n.label || b.pluginName))
            .slice(0, 2)
            .join(' · ')}
        </div>
      )}
    </article>
  );
}
