import { memo, useEffect, useMemo, useState, type ReactNode } from 'react';
import { ChevronDown, Dices, LoaderCircle, RotateCcw, Trash2 } from './icons';
import type { CharacterCard, Illustration, Message } from '../types';
import { loadIllustrationData } from '../lib/illustrationCache';
import { stripImageBlocks, weaveAnchoredIllustrations } from '../lib/illustrator';
import { displayText, splitDisplaySegments } from '../lib/regex';
import { parseReplyTags } from '../lib/tags';
import { CardFrame, hashHtmlSignature } from './CardFrame';

interface Props {
  card: CharacterCard | null;
  message: Message;
  maxSeq: number;
  content: string;
  /** 后端 EJS 显示渲染后的正文；没有模板/渲染钩子的楼层不传。 */
  rendered?: string;
  /** 后端合并后的显示侧正则（含工作台叠加后的卡正则 + 当前启用预设正则）。 */
  displayRegexScripts?: Record<string, unknown>[] | null;
  streaming?: boolean;
  chatId?: string;
  profileId?: string;
  frameData?: Record<string, unknown> | null;
  messageIndex?: number;
  readOnly?: boolean;
  onFrameSend?: (text: string, trigger: boolean) => void;
  onFrameInput?: (text: string) => void;
  onFrameTrigger?: () => void;
  onFrameSetMessage?: (index: number, text?: string, swipe?: number) => void;
  onFrameMutated?: () => void;
  notify?: (message: string) => void;
  illustrations?: Illustration[];
  busy?: boolean;
  onRedrawIllustration?: (messageId: number, id: string, prompt: string) => Promise<void>;
  onRerollIllustration?: (messageId: number, id: string) => Promise<void>;
  onDeleteIllustration?: (messageId: number, id: string) => Promise<void>;
}

const hasHtml = /<(?:div|span|p|table|details|summary|section|article|ul|ol|li|h[1-6]|blockquote|code|pre|img|svg)\b/i;
const allowedTags = new Set([
  'div', 'span', 'p', 'br', 'hr', 'details', 'summary', 'section', 'article',
  'table', 'thead', 'tbody', 'tr', 'th', 'td', 'ul', 'ol', 'li', 'h1', 'h2', 'h3',
  'h4', 'h5', 'h6', 'blockquote', 'code', 'pre', 'strong', 'b', 'em', 'i', 'u',
  'small', 'sup', 'sub', 'mark', 'kbd', 'a', 'img', 'figure', 'figcaption',
]);
const allowedStyles = new Set([
  'color', 'background-color', 'border-color', 'border-width', 'border-style',
  'border-radius', 'padding', 'margin', 'text-align', 'font-weight', 'font-style',
  'font-size', 'line-height', 'width', 'max-width', 'min-width', 'display',
  'grid-template-columns', 'gap', 'justify-content', 'align-items', 'opacity',
]);

export const MessageContent = memo(function MessageContent({
  card,
  message,
  maxSeq,
  content,
  rendered,
  displayRegexScripts,
  streaming,
  chatId,
  profileId,
  frameData,
  messageIndex,
  readOnly,
  onFrameSend,
  onFrameInput,
  onFrameTrigger,
  onFrameSetMessage,
  onFrameMutated,
  notify,
  illustrations,
  busy,
  onRedrawIllustration,
  onRerollIllustration,
  onDeleteIllustration,
}: Props) {
  const depth = Math.max(0, maxSeq - message.seq);
  // 先跑显示侧正则（含工作台叠加后的卡正则 + 启用预设正则），再拆回复标签：
  // 这样针对 <status>/<story>/<think>/<KaidanCoverImpl/> 的 HTML 渲染正则不会因标签被提前剥离而失效。
  const regexed = useMemo(
    () => displayText(card, rendered ?? content, message.role === 'user' ? 1 : 2, depth, undefined, displayRegexScripts)
      .replace(/<a\s+name=["'][^"']*["'][^>]*>\s*<\/a>/gi, ''),
    [card, rendered, content, message.role, depth, displayRegexScripts],
  );
  const tags = useMemo(() => parseReplyTags(regexed), [regexed]);
  const [recapOpen, setRecapOpen] = useState(false);
  const [planOpen, setPlanOpen] = useState(false);
  const [thinkOpen, setThinkOpen] = useState(false);

  if (streaming) return <div className="message-content plain">{content}<span className="stream-caret" /></div>;

  return <div className="message-tags">
    {tags.status && <div className="reply-status">{tags.status}</div>}
    {tags.content.trim() && (
      <BodyBlock
        message={message}
        renderedText={tags.content}
        chatId={chatId}
        profileId={profileId}
        frameData={frameData}
        messageIndex={messageIndex}
        readOnly={readOnly}
        onFrameSend={onFrameSend}
        onFrameInput={onFrameInput}
        onFrameTrigger={onFrameTrigger}
        onFrameSetMessage={onFrameSetMessage}
        onFrameMutated={onFrameMutated}
        notify={notify}
        illustrations={illustrations}
        busy={busy}
        onRedrawIllustration={onRedrawIllustration}
        onRerollIllustration={onRerollIllustration}
        onDeleteIllustration={onDeleteIllustration}
      />
    )}
    {tags.recap && <FoldBlock label="前情提要" open={recapOpen} onToggle={() => setRecapOpen((value) => !value)} text={tags.recap} />}
    {tags.plan && <FoldBlock label="构思" open={planOpen} onToggle={() => setPlanOpen((value) => !value)} text={tags.plan} />}
    {tags.think && <FoldBlock label="思考" open={thinkOpen} onToggle={() => setThinkOpen((value) => !value)} text={tags.think} />}
  </div>;
});

function InlineIllustrationFigure({
  chatId,
  messageId,
  record,
  busy,
  onRedraw,
  onReroll,
  onDelete,
}: {
  chatId: string;
  messageId: number;
  record: Illustration;
  busy?: boolean;
  onRedraw?: (messageId: number, id: string, prompt: string) => Promise<void>;
  onReroll?: (messageId: number, id: string) => Promise<void>;
  onDelete?: (messageId: number, id: string) => Promise<void>;
}) {
  const [src, setSrc] = useState('');
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState(record.prompt);
  useEffect(() => {
    setDraft(record.prompt);
  }, [record.id, record.prompt]);
  useEffect(() => {
    let alive = true;
    setSrc('');
    void loadIllustrationData(chatId, record.id).then((data) => {
      if (alive) setSrc(data);
    }).catch(() => undefined);
    return () => { alive = false; };
  }, [chatId, record.id]);
  return (
    <figure className="inline-illustration">
      <div className="illustration-main">
        {src ? <img src={src} alt={record.prompt.slice(0, 80)} loading="lazy" /> : <span className="illustration-loading"><LoaderCircle size={16} className="spin" /></span>}
      </div>
      <div className="illustration-caption">
        <span>{record.model || '插图'}{record.seed !== null ? ` · seed ${record.seed}` : ''}</span>
        <div className="illustration-actions">
          {onReroll && <button type="button" disabled={busy} onClick={() => void onReroll(messageId, record.id)}><Dices size={13} />重抽</button>}
          {onRedraw && <button type="button" disabled={busy} onClick={() => setEditing((v) => !v)}><RotateCcw size={13} />改词</button>}
          {onDelete && <button type="button" className="danger" disabled={busy} onClick={() => void onDelete(messageId, record.id)}><Trash2 size={13} />删除</button>}
        </div>
      </div>
      {editing && onRedraw && (
        <div className="message-editor" style={{ marginTop: 6 }}>
          <textarea rows={3} value={draft} onChange={(e) => setDraft(e.target.value)} spellCheck={false} />
          <div className="message-editor-actions">
            <button type="button" className="text-button" disabled={busy || !draft.trim()} onClick={() => { setEditing(false); void onRedraw(messageId, record.id, draft); }}>重新绘制</button>
            <button type="button" className="text-button" onClick={() => setEditing(false)}>取消</button>
          </div>
        </div>
      )}
    </figure>
  );
}

/** 对齐 Kotlin `RichText.kt` 的轻量正文排版：引用、标题、代码块、分隔线，以及行内粗体/斜体动作/删除线/行内代码。 */
function renderInlineProse(text: string): ReactNode[] {
  const tokenRe = /(`[^`\n]+`|\*\*[^*\n]+?\*\*|~~[^~\n]+?~~|\*[^*\n]+?\*)/g;
  const out: ReactNode[] = [];
  let cursor = 0;
  let key = 0;
  for (const match of text.matchAll(tokenRe)) {
    const idx = match.index ?? 0;
    if (idx > cursor) out.push(text.slice(cursor, idx));
    const token = match[0];
    if (token.startsWith('`') && token.endsWith('`')) {
      out.push(<code key={key++} className="prose-code">{token.slice(1, -1)}</code>);
    } else if (token.startsWith('**') && token.endsWith('**')) {
      out.push(<strong key={key++}>{token.slice(2, -2)}</strong>);
    } else if (token.startsWith('~~') && token.endsWith('~~')) {
      out.push(<del key={key++}>{token.slice(2, -2)}</del>);
    } else if (token.startsWith('*') && token.endsWith('*')) {
      out.push(<em key={key++} className="prose-action">{token.slice(1, -1)}</em>);
    } else {
      out.push(token);
    }
    cursor = idx + token.length;
  }
  if (cursor < text.length) out.push(text.slice(cursor));
  return out;
}

function RichProse({ text }: { text: string }) {
  const blocks = useMemo(() => {
    const lines = text.replace(/\r\n/g, '\n').split('\n');
    const result: Array<
      | { kind: 'p'; text: string }
      | { kind: 'quote'; text: string }
      | { kind: 'heading'; level: number; text: string }
      | { kind: 'code'; text: string }
      | { kind: 'hr' }
    > = [];
    let para: string[] = [];
    let quote: string[] = [];
    let inCode = false;
    let codeLines: string[] = [];
    const flushPara = () => {
      if (para.length) { result.push({ kind: 'p', text: para.join('\n') }); para = []; }
    };
    const flushQuote = () => {
      if (quote.length) { result.push({ kind: 'quote', text: quote.join('\n') }); quote = []; }
    };
    for (const line of lines) {
      if (line.trimStart().startsWith('```')) {
        flushPara(); flushQuote();
        if (inCode) {
          result.push({ kind: 'code', text: codeLines.join('\n') });
          codeLines = [];
          inCode = false;
        } else {
          inCode = true;
        }
        continue;
      }
      if (inCode) { codeLines.push(line); continue; }
      const trimmed = line.trim();
      if (!trimmed) { flushPara(); flushQuote(); continue; }
      if (/^(?:---+|\*\*\*+|___+)$/.test(trimmed)) {
        flushPara(); flushQuote(); result.push({ kind: 'hr' }); continue;
      }
      const hMatch = trimmed.match(/^(#{1,3})\s+(.+)$/);
      if (hMatch) {
        flushPara(); flushQuote(); result.push({ kind: 'heading', level: hMatch[1].length, text: hMatch[2] }); continue;
      }
      if (trimmed.startsWith('>')) {
        flushPara();
        quote.push(trimmed.replace(/^>\s?/, ''));
        continue;
      }
      flushQuote();
      para.push(line);
    }
    if (inCode && codeLines.length) result.push({ kind: 'code', text: codeLines.join('\n') });
    flushPara(); flushQuote();
    return result;
  }, [text]);

  if (blocks.length === 0) return null;
  return (
    <div className="rich-prose">
      {blocks.map((block, idx) => {
        if (block.kind === 'hr') return <hr key={idx} className="prose-hr" />;
        if (block.kind === 'code') return <pre key={idx} className="prose-pre"><code>{block.text}</code></pre>;
        if (block.kind === 'heading') {
          return <h4 key={idx} className={`prose-heading h${block.level}`}>{renderInlineProse(block.text)}</h4>;
        }
        if (block.kind === 'quote') {
          return <blockquote key={idx} className="prose-quote">{renderInlineProse(block.text)}</blockquote>;
        }
        return <p key={idx} className="prose-p">{renderInlineProse(block.text)}</p>;
      })}
    </div>
  );
}

function PlainTextBlock({
  text,
  chatId,
  messageId,
  selectedInline,
  busy,
  onRedrawIllustration,
  onRerollIllustration,
  onDeleteIllustration,
}: {
  text: string;
  chatId?: string;
  messageId: number;
  selectedInline: Illustration[];
  busy?: boolean;
  onRedrawIllustration?: (messageId: number, id: string, prompt: string) => Promise<void>;
  onRerollIllustration?: (messageId: number, id: string) => Promise<void>;
  onDeleteIllustration?: (messageId: number, id: string) => Promise<void>;
}) {
  if (chatId && selectedInline.length > 0) {
    const { pieces } = weaveAnchoredIllustrations(text, selectedInline);
    if (pieces.some((piece) => piece.kind === 'image')) {
      return (
        <div className="message-content plain woven">
          {pieces.map((piece, idx) =>
            piece.kind === 'text' ? (
              <div key={`t-${idx}`} className="plain-segment"><RichProse text={piece.text} /></div>
            ) : (
              <InlineIllustrationFigure
                key={piece.record.id}
                chatId={chatId}
                messageId={messageId}
                record={piece.record}
                busy={busy}
                onRedraw={onRedrawIllustration}
                onReroll={onRerollIllustration}
                onDelete={onDeleteIllustration}
              />
            ),
          )}
        </div>
      );
    }
  }
  const cleaned = text.includes('<imgthink>') || text.toLowerCase().includes('image###')
    ? stripImageBlocks(text)
    : text;
  return <div className="message-content plain"><RichProse text={cleaned} /></div>;
}

function BodyBlock({
  message,
  renderedText,
  chatId,
  profileId,
  frameData,
  messageIndex,
  readOnly,
  onFrameSend,
  onFrameInput,
  onFrameTrigger,
  onFrameSetMessage,
  onFrameMutated,
  notify,
  illustrations,
  busy,
  onRedrawIllustration,
  onRerollIllustration,
  onDeleteIllustration,
}: {
  message: Message;
  renderedText: string;
  chatId?: string;
  profileId?: string;
  frameData?: Record<string, unknown> | null;
  messageIndex?: number;
  readOnly?: boolean;
  onFrameSend?: (text: string, trigger: boolean) => void;
  onFrameInput?: (text: string) => void;
  onFrameTrigger?: () => void;
  onFrameSetMessage?: (index: number, text?: string, swipe?: number) => void;
  onFrameMutated?: () => void;
  notify?: (message: string) => void;
  illustrations?: Illustration[];
  busy?: boolean;
  onRedrawIllustration?: (messageId: number, id: string, prompt: string) => Promise<void>;
  onRerollIllustration?: (messageId: number, id: string) => Promise<void>;
  onDeleteIllustration?: (messageId: number, id: string) => Promise<void>;
}) {
  const selectedInline = useMemo(
    () => (illustrations ?? []).filter((item) => item.selected && ((item.anchor && item.anchor.trim().length >= 4) || item.block !== null)),
    [illustrations],
  );
  const segments = useMemo(() => splitDisplaySegments(renderedText), [renderedText]);

  if (segments.some((seg) => seg.kind === 'html')) {
    return (
      <div className="message-segments">
        {segments.map((seg, idx) =>
          seg.kind === 'html' ? (
            <HtmlSegmentPanel
              key={`h-${idx}`}
              html={seg.html}
              title={`第 ${message.seq} 楼 HTML 面板`}
              chatId={chatId}
              profileId={profileId}
              data={frameData}
              messageIndex={messageIndex ?? message.seq}
              readOnly={readOnly}
              onSend={onFrameSend}
              onInput={onFrameInput}
              onTrigger={onFrameTrigger}
              onSetMessage={onFrameSetMessage}
              onMutated={onFrameMutated}
              notify={notify}
            />
          ) : hasHtml.test(seg.text) ? (
            <div key={`hi-${idx}`} className="message-content html-inline" dangerouslySetInnerHTML={{ __html: sanitizeHtml(seg.text) }} />
          ) : (
            <PlainTextBlock
              key={`p-${idx}`}
              text={seg.text}
              chatId={chatId}
              messageId={message.id}
              selectedInline={selectedInline}
              busy={busy}
              onRedrawIllustration={onRedrawIllustration}
              onRerollIllustration={onRerollIllustration}
              onDeleteIllustration={onDeleteIllustration}
            />
          ),
        )}
      </div>
    );
  }

  if (hasHtml.test(renderedText)) {
    return <div className="message-content html-inline" dangerouslySetInnerHTML={{ __html: sanitizeHtml(renderedText) }} />;
  }
  return (
    <PlainTextBlock
      text={renderedText}
      chatId={chatId}
      messageId={message.id}
      selectedInline={selectedInline}
      busy={busy}
      onRedrawIllustration={onRedrawIllustration}
      onRerollIllustration={onRerollIllustration}
      onDeleteIllustration={onDeleteIllustration}
    />
  );
}

function HtmlSegmentPanel({
  html,
  title,
  chatId,
  profileId,
  data,
  messageIndex,
  readOnly,
  onSend,
  onInput,
  onTrigger,
  onSetMessage,
  onMutated,
  notify,
}: {
  html: string;
  title: string;
  chatId?: string;
  profileId?: string;
  data?: Record<string, unknown> | null;
  messageIndex: number;
  readOnly?: boolean;
  onSend?: (text: string, trigger: boolean) => void;
  onInput?: (text: string) => void;
  onTrigger?: () => void;
  onSetMessage?: (index: number, text?: string, swipe?: number) => void;
  onMutated?: () => void;
  notify?: (message: string) => void;
}) {
  const [expanded, setExpanded] = useState(false);
  const [clipped, setClipped] = useState(false);
  const htmlSig = useMemo(() => hashHtmlSignature(html), [html]);
  return (
    <div className={`message-content html-panel ${expanded ? 'expanded' : ''}`}>
      <CardFrame
        key={htmlSig}
        html={html}
        title={title}
        chatId={chatId}
        profileId={profileId}
        data={data}
        messageIndex={messageIndex}
        readOnly={readOnly}
        expanded={expanded}
        onClippedChange={setClipped}
        onSend={onSend}
        onInput={onInput}
        onTrigger={onTrigger}
        onSetMessage={onSetMessage}
        onMutated={onMutated}
        notify={notify}
      />
      {(clipped || expanded) && (
        <button className="panel-expand" onClick={() => setExpanded((value) => !value)}>
          {expanded ? '收起面板' : '展开面板'}
        </button>
      )}
    </div>
  );
}

function FoldBlock({ label, text, open, onToggle }: { label: string; text: string; open: boolean; onToggle: () => void }) {
  return <div className={`reply-fold ${open ? 'open' : ''}`}>
    <button type="button" className="reply-fold-head" onClick={onToggle}>
      <ChevronDown size={13} className="fold-chevron" />
      <span>{label}</span>
    </button>
    {open && <div className="reply-fold-body">{text}</div>}
  </div>;
}

function sanitizeHtml(html: string): string {
  const parsed = new DOMParser().parseFromString(html, 'text/html');
  return Array.from(parsed.body.childNodes).map(serialize).join('');
}

function serialize(node: Node): string {
  if (node.nodeType === Node.TEXT_NODE) return escapeText(node.textContent ?? '');
  if (node.nodeType !== Node.ELEMENT_NODE) return '';
  const element = node as HTMLElement;
  const tag = element.tagName.toLowerCase();
  if (tag === 'script' || tag === 'style' || tag === 'iframe' || tag === 'object' || tag === 'embed') return '';
  const children = Array.from(element.childNodes).map(serialize).join('');
  if (!allowedTags.has(tag)) return children;
  const attributes: string[] = [];
  const className = element.getAttribute('class');
  if (className && /^[a-zA-Z0-9 _\-:.]*$/.test(className)) attributes.push(`class="${escapeAttribute(className)}"`);
  const style = sanitizeStyle(element.getAttribute('style') ?? '');
  if (style) attributes.push(`style="${escapeAttribute(style)}"`);
  if (tag === 'img') {
    const source = element.getAttribute('src') ?? '';
    if (/^(https:\/\/|data:image\/)/i.test(source)) {
      attributes.push(`src="${escapeAttribute(source)}"`, 'loading="lazy"');
    } else {
      return '';
    }
    const alt = element.getAttribute('alt') ?? '';
    if (alt) attributes.push(`alt="${escapeAttribute(alt)}"`);
  }
  if (tag === 'a') {
    const href = element.getAttribute('href') ?? '';
    if (/^https:\/\//i.test(href)) attributes.push(`href="${escapeAttribute(href)}"`, 'target="_blank"', 'rel="noreferrer"');
  }
  const voidTag = ['br', 'hr', 'img'].includes(tag);
  return `<${tag}${attributes.length ? ` ${attributes.join(' ')}` : ''}>${voidTag ? '' : children}${voidTag ? '' : `</${tag}>`}`;
}

function sanitizeStyle(style: string): string {
  return style
    .split(';')
    .map((declaration) => declaration.trim())
    .filter(Boolean)
    .map((declaration) => {
      const separator = declaration.indexOf(':');
      if (separator < 0) return '';
      const property = declaration.slice(0, separator).trim().toLowerCase();
      const value = declaration.slice(separator + 1).trim();
      if (!allowedStyles.has(property)) return '';
      if (/url\s*\(|expression\s*\(|javascript:|@import/i.test(value)) return '';
      return `${property}: ${value}`;
    })
    .filter(Boolean)
    .join('; ');
}

function escapeText(value: string): string {
  return value.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}
function escapeAttribute(value: string): string {
  return escapeText(value).replace(/"/g, '&quot;');
}
