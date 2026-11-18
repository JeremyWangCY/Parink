import { useMemo, useState } from 'react';
import { ChevronDown } from './icons';
import type { CharacterCard, Message } from '../types';
import { displayText } from '../lib/regex';
import { parseReplyTags } from '../lib/tags';

interface Props {
  card: CharacterCard | null;
  message: Message;
  maxSeq: number;
  content: string;
  /** 后端 EJS 显示渲染后的正文；没有模板/渲染钩子的楼层不传。 */
  rendered?: string;
  streaming?: boolean;
}

const fullDocument = /(?:<!doctype\s+html|<html\b|<body\b|<head\b|<style\b)/i;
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

export function MessageContent({ card, message, maxSeq, content, rendered, streaming }: Props) {
  const depth = Math.max(0, maxSeq - message.seq);
  const tags = useMemo(() => parseReplyTags(content), [content]);
  const [recapOpen, setRecapOpen] = useState(false);
  const [planOpen, setPlanOpen] = useState(false);
  const [thinkOpen, setThinkOpen] = useState(false);

  if (streaming) return <div className="message-content plain">{content}<span className="stream-caret" /></div>;

  return <div className="message-tags">
    {tags.status && <div className="reply-status">{tags.status}</div>}
    {tags.content.trim() && <BodyBlock card={card} message={message} depth={depth} text={tags.content} rendered={rendered} />}
    {tags.recap && <FoldBlock label="前情提要" open={recapOpen} onToggle={() => setRecapOpen((value) => !value)} text={tags.recap} />}
    {tags.plan && <FoldBlock label="构思" open={planOpen} onToggle={() => setPlanOpen((value) => !value)} text={tags.plan} />}
    {tags.think && <FoldBlock label="思考" open={thinkOpen} onToggle={() => setThinkOpen((value) => !value)} text={tags.think} />}
  </div>;
}

function BodyBlock({ card, message, depth, text, rendered }: { card: CharacterCard | null; message: Message; depth: number; text: string; rendered?: string }) {
  const renderedText = useMemo(
    () => displayText(card, rendered ?? text, message.role === 'user' ? 1 : 2, depth),
    [card, text, rendered, depth, message.role],
  );
  const [expanded, setExpanded] = useState(false);
  if (fullDocument.test(renderedText)) {
    return <div className={`message-content html-panel ${expanded ? 'expanded' : ''}`}>
      <iframe title={`第 ${message.seq} 楼 HTML 面板`} sandbox="" srcDoc={renderedText} referrerPolicy="no-referrer" />
      <button className="panel-expand" onClick={() => setExpanded((value) => !value)}>{expanded ? '收起面板' : '展开面板'}</button>
    </div>;
  }
  if (hasHtml.test(renderedText)) {
    return <div className="message-content html-inline" dangerouslySetInnerHTML={{ __html: sanitizeHtml(renderedText) }} />;
  }
  return <div className="message-content plain">{renderedText}</div>;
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
