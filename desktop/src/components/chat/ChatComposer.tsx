import { useLayoutEffect, type RefObject } from 'react';
import { Dices, LoaderCircle, RotateCcw, Send, Square, X } from '../icons';
import type { UiaAttrs } from '../../lib/uia';
import type { AcuDiceSuggestion, CharacterCard, GenerationEvent, Message, PluginContributionBundle, PluginSlotAction } from '../../types';
import type { ScriptButtonItem } from '../ScriptOverlay';
import { isSubmitEnter } from '../../lib/ime';

interface ChatComposerProps {
  card: CharacterCard;
  profileId: string;
  busy: boolean;
  generation: GenerationEvent | null;
  speechError: string;
  lastMessage?: Message;
  draft: string;
  composerRef: RefObject<HTMLTextAreaElement | null>;
  diceSuggestions: AcuDiceSuggestion[];
  chipOptions: string[];
  rollingSuggestionIdx: number | null;
  selectedSuggestionIdx: number | null;
  pendingDiceOutcome: string;
  showDiceOutcome: boolean;
  scriptButtons: ScriptButtonItem[];
  pluginContribs: PluginContributionBundle[];
  toolsDrawerOpen: boolean;
  composerUia: UiaAttrs;
  sendUia: UiaAttrs;
  stopUia: UiaAttrs;
  onDraftChange: (text: string) => void;
  onSubmit: () => void;
  onStop: () => Promise<void>;
  onResume?: (messageId: number) => Promise<void>;
  onPickSuggestion: (item: AcuDiceSuggestion, index: number) => Promise<void>;
  onPickProseOption: (option: string) => void;
  onClearDiceOutcome: () => void;
  onClickScriptButton: (script: string, name: string) => void;
  onOpenPlugins?: () => void;
  onTriggerPluginAction: (bundle: PluginContributionBundle, action: PluginSlotAction) => Promise<void>;
  onToggleToolsDrawer: () => void;
  onCloseToolsDrawer: () => void;
}

export function ChatComposer({
  card,
  profileId,
  busy,
  generation,
  speechError,
  lastMessage,
  draft,
  composerRef,
  diceSuggestions,
  chipOptions,
  rollingSuggestionIdx,
  selectedSuggestionIdx,
  pendingDiceOutcome,
  showDiceOutcome,
  scriptButtons,
  pluginContribs,
  toolsDrawerOpen,
  composerUia,
  sendUia,
  stopUia,
  onDraftChange,
  onSubmit,
  onStop,
  onResume,
  onPickSuggestion,
  onPickProseOption,
  onClearDiceOutcome,
  onClickScriptButton,
  onOpenPlugins,
  onTriggerPluginAction,
  onToggleToolsDrawer,
  onCloseToolsDrawer,
}: ChatComposerProps) {
  const gorpSettings = (card.extensions as Record<string, Record<string, unknown>> | undefined)?.gorp_settings;
  const tableOptsOn = gorpSettings?.options !== false;
  const proseOptsOn = gorpSettings?.proseOptions === true;
  const visibleTableOpts = tableOptsOn ? diceSuggestions : [];
  const visibleProseOpts = proseOptsOn && visibleTableOpts.length === 0 ? chipOptions : [];
  const showOptions = (visibleTableOpts.length > 0 || visibleProseOpts.length > 0) && lastMessage?.role === 'assistant' && !busy;

  const strips = pluginContribs
    .filter((b) => !b.disabledSlots.includes('composerStrip') && b.contributes.composerStrip.length > 0)
    .flatMap((b) => b.contributes.composerStrip.map((s) => ({ bundle: b, strip: s })));

  const actions = pluginContribs
    .filter((b) => !b.disabledSlots.includes('composerActions') && b.contributes.composerActions.length > 0)
    .flatMap((b) => b.contributes.composerActions.map((a) => ({ bundle: b, action: a })))
    .slice(0, 8);

  const pluginTools = pluginContribs
    .filter((b) => !b.disabledSlots.includes('composerTools') && b.contributes.composerTools.length > 0)
    .flatMap((b) => b.contributes.composerTools.map((tool) => ({ bundle: b, tool })))
    .slice(0, 8);

  // 输入框按草稿内容长高（最多 max-height，之后自身滚动）。
  // 固定 rows={1} 会让多行草稿被裁掉——29 字两行草稿实测被切掉 108px。
  useLayoutEffect(() => {
    const el = composerRef.current;
    if (!el) return;
    // 单测用的迷你 DOM 没有 getComputedStyle，跳过自适应即可。
    if (typeof globalThis.getComputedStyle !== 'function') return;
    el.style.height = 'auto';
    const max = parseFloat(globalThis.getComputedStyle(el).maxHeight);
    const next = Number.isFinite(max) ? Math.min(el.scrollHeight, max) : el.scrollHeight;
    el.style.height = `${next}px`;
    el.style.overflowY = el.scrollHeight > next + 1 ? 'auto' : 'hidden';
  }, [draft, composerRef]);

  return (
    <div className="composer-wrap">
      {generation?.error && <div className="error-banner composer-error">{generation.error}</div>}
      {speechError && <div className="error-banner composer-error">朗读：{speechError}</div>}

      {showOptions && (
        <div className="option-chips" aria-label="候选行动">
          {visibleTableOpts.map((item, index) => {
            const hasRoll = Boolean(item.command?.trim() && item.command.trim() !== '无' && item.fixed !== '无' && !item.error);
            const isHard = /困难|极难|极限/.test(`${item.caption} ${item.command}`);
            const isSelected = selectedSuggestionIdx === index;
            return (
              <button
                key={`sug-${index}-${item.label}`}
                type="button"
                className={`option-chip option-chip-check${hasRoll ? ' has-check' : ''}${isSelected ? ' active' : ''}`}
                disabled={rollingSuggestionIdx !== null}
                onClick={() => void onPickSuggestion(item, index)}
              >
                <span className="option-chip-text">{item.label}</span>
                {item.caption && item.caption !== '无' && (
                  <span className={`option-check-badge${isHard ? ' is-hard' : ''}`}>
                    {rollingSuggestionIdx === index ? <LoaderCircle size={11} className="spin" /> : hasRoll ? <Dices size={11} /> : null}
                    {item.caption}
                  </span>
                )}
              </button>
            );
          })}
          {visibleProseOpts.map((option, index) => (
            <button key={`${index}-${option}`} type="button" className="option-chip" onClick={() => onPickProseOption(option)}>
              {option}
            </button>
          ))}
        </div>
      )}

      {scriptButtons.length > 0 && !busy && (
        <div className="option-chips script-buttons">
          <span className="option-chips-label">脚本功能</span>
          {scriptButtons.map((btn, index) => (
            <button
              key={`${btn.script}:${btn.name}:${index}`}
              type="button"
              className="option-chip"
              onClick={() => onClickScriptButton(btn.script, btn.name)}
            >
              {btn.name}
            </button>
          ))}
        </div>
      )}

      {strips.length > 0 && (
        <div className="plugin-composer-strip">
          {strips.map(({ bundle, strip }) => (
            <button
              key={`${bundle.pluginId}:${strip.id}`}
              type="button"
              onClick={() => {
                if (strip.panel) onOpenPlugins?.();
                else void onTriggerPluginAction(bundle, { id: strip.id, label: strip.text || bundle.pluginName });
              }}
            >
              {strip.text || bundle.pluginName}
            </button>
          ))}
        </div>
      )}

      {actions.length > 0 && !busy && (
        <div className="option-chips plugin-composer-actions">
          {actions.map(({ bundle, action }) => (
            <button
              key={`${bundle.pluginId}:${action.id}`}
              type="button"
              className="option-chip"
              onClick={() => void onTriggerPluginAction(bundle, action)}
            >
              {action.label}
            </button>
          ))}
        </div>
      )}

      {toolsDrawerOpen && pluginTools.length > 0 && !busy && (
        <div className="composer-tools-drawer">
          {pluginTools.map(({ bundle, tool }) => (
            <button
              key={`${bundle.pluginId}:${tool.id}`}
              type="button"
              className="secondary"
              onClick={() => {
                onCloseToolsDrawer();
                void onTriggerPluginAction(bundle, tool);
              }}
            >
              {tool.label}
            </button>
          ))}
        </div>
      )}

      <div className="composer">
        {!busy && lastMessage?.role === 'user' && onResume && (
          <div className="composer-dice-note">
            <span>上一条发言已保存，尚未收到回复</span>
            <button type="button" className="secondary" disabled={!profileId} onClick={() => void onResume(lastMessage.id)}>
              <RotateCcw size={14} />重试回复
            </button>
          </div>
        )}
        <div className="composer-main">
          {pluginTools.length > 0 && (
            <button
              type="button"
              className={`icon-button composer-tool-btn${toolsDrawerOpen ? ' active' : ''}`}
              aria-label="插件工具"
              disabled={busy}
              onClick={onToggleToolsDrawer}
            >
              +
            </button>
          )}
          <textarea
            ref={composerRef}
            {...composerUia}
            value={draft}
            onChange={(event) => onDraftChange(event.target.value)}
            onKeyDown={(event) => {
              if (isSubmitEnter(event) && (event.ctrlKey || event.metaKey)) {
                event.preventDefault();
                onSubmit();
              }
            }}
            placeholder={profileId ? '输入你的行动或对白…' : '请先在设置中心配置模型'}
            disabled={busy}
            rows={1}
          />
          <div className="composer-actions">
            {draft.length > 0 && <span className="composer-count">{`${draft.length} 字`}</span>}
            {busy ? (
              <button className="stop-button" {...stopUia} onClick={() => void onStop()}>
                <Square size={14} fill="currentColor" />停止并保留
              </button>
            ) : (
              <button className="send-button" {...sendUia} disabled={!draft.trim() || !profileId} onClick={onSubmit}>
                <Send size={15} />发送
              </button>
            )}
          </div>
        </div>
        {pendingDiceOutcome && showDiceOutcome && !busy && (
          <div className="composer-dice-note" role="status" aria-live="polite">
            <Dices size={12} />
            <span>{pendingDiceOutcome}</span>
            <button type="button" className="icon-button" aria-label="清除掷骰结果" onClick={onClearDiceOutcome}>
              <X size={12} />
            </button>
          </div>
        )}
      </div>
    </div>
  );
}
