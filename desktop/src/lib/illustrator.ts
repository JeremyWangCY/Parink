const IMG_THINK_RE = /<imgthink>[\s\S]*?(?:<\/imgthink>|$)/gi;
const IMAGE_BLOCK_RE = /(?:【([^】\n]{1,40})】[ \t]*\n\s*)?image###([\s\S]*?)(?:###|$)/gi;
const ANCHOR_SUFFIX_LEN = 12;

export type ImageSegment =
  | { kind: 'text'; text: string }
  | { kind: 'block'; index: number; title: string };

export type WovenPiece<T> =
  | { kind: 'text'; text: string }
  | { kind: 'image'; record: T };

function trimEdgeNewlines(value: string): string {
  return value.replace(/^\n+|\n+$/g, '');
}

/** 剥离 `<imgthink>…</imgthink>` 思考过程与 `image###…###` 协议块，仅保留可见正文。 */
export function stripImageBlocks(text: string): string {
  return splitImageBlocks(text)
    .filter((seg): seg is Extract<ImageSegment, { kind: 'text' }> => seg.kind === 'text')
    .map((seg) => seg.text)
    .join('\n\n');
}

/** 对齐 Kotlin `ImageBlocks.split`：剥除 `<imgthink>` 并把完整 `image###…###` 块拆成块占位。 */
export function splitImageBlocks(text: string): ImageSegment[] {
  const source = text.replace(IMG_THINK_RE, '');
  if (!source.toLowerCase().includes('image###')) {
    return trimEdgeNewlines(source).trim() ? [{ kind: 'text', text: source }] : [];
  }
  const segments: ImageSegment[] = [];
  let start = 0;
  let index = 0;
  const re = new RegExp(IMAGE_BLOCK_RE.source, 'gi');
  for (const match of source.matchAll(re)) {
    const matchIndex = match.index ?? 0;
    const before = trimEdgeNewlines(source.slice(start, matchIndex));
    if (before.trim()) {
      segments.push({ kind: 'text', text: before });
    }
    if (match[0].endsWith('###')) {
      segments.push({ kind: 'block', index: index++, title: (match[1] ?? '').trim() });
    }
    start = matchIndex + match[0].length;
  }
  const tail = trimEdgeNewlines(source.slice(start));
  if (tail.trim()) {
    segments.push({ kind: 'text', text: tail });
  }
  return segments;
}

/**
 * 对齐 Kotlin `Illustrator.weave`：
 * 把带锚点或块索引的插图插回所属段落后面，找不到全句时退回到末尾 12 字；
 * 未匹配到位置的图原样留在 `leftover` 供楼尾栏展示。
 */
export function weaveAnchoredIllustrations<
  T extends { id: string; anchor?: string | null; block?: number | null },
>(text: string, records: T[]): { pieces: WovenPiece<T>[]; leftover: T[] } {
  const pending = [...records];
  const segments = splitImageBlocks(text);
  const pieces: WovenPiece<T>[] = [];

  for (const segment of segments) {
    if (segment.kind === 'block') {
      const idx = pending.findIndex((item) => item.block === segment.index);
      if (idx >= 0) {
        const [record] = pending.splice(idx, 1);
        pieces.push({ kind: 'image', record });
      }
      continue;
    }

    if (pending.length === 0) {
      if (segment.text.trim()) pieces.push({ kind: 'text', text: segment.text });
      continue;
    }

    const cuts: Array<{ end: number; order: number; record: T }> = [];
    pending.forEach((record, order) => {
      const anchor = (record.anchor ?? '').trim();
      if (anchor.length < 4) return;
      const keys = [anchor, anchor.slice(-ANCHOR_SUFFIX_LEN)].filter((k) => k.length >= 4);
      let hit = -1;
      for (const key of keys) {
        const pos = segment.text.indexOf(key);
        if (pos >= 0) {
          hit = pos + key.length;
          break;
        }
      }
      if (hit < 0) return;
      const nl = segment.text.indexOf('\n', hit);
      const end = nl < 0 ? segment.text.length : nl;
      cuts.push({ end, order, record });
    });

    cuts.sort((a, b) => a.end - b.end || a.order - b.order);

    let start = 0;
    for (const cut of cuts) {
      const slice = trimEdgeNewlines(segment.text.slice(start, cut.end));
      if (slice.trim()) pieces.push({ kind: 'text', text: slice });
      pieces.push({ kind: 'image', record: cut.record });
      const removeIdx = pending.indexOf(cut.record);
      if (removeIdx >= 0) pending.splice(removeIdx, 1);
      start = cut.end;
    }

    const rest = trimEdgeNewlines(segment.text.slice(start));
    if (rest.trim()) pieces.push({ kind: 'text', text: rest });
  }

  return { pieces, leftover: pending };
}
