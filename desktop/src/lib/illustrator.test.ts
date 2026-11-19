import { describe, expect, it } from 'vitest';
import { splitImageBlocks, stripImageBlocks, weaveAnchoredIllustrations } from './illustrator';

interface StubRecord {
  id: string;
  anchor?: string | null;
  block?: number | null;
}

describe('illustrator weaving & image block parsing', () => {
  it('strips imgthink and splits image### blocks cleanly', () => {
    const raw =
      '<imgthink>思考细节</imgthink>\n第一段走过站台。\n【站台微光】\nimage###\nScene Composition: rain, station;\n###\n第二段抬头看钟。';
    const segs = splitImageBlocks(raw);
    expect(segs).toHaveLength(3);
    expect(segs[0]).toEqual({ kind: 'text', text: '第一段走过站台。' });
    expect(segs[1]).toEqual({ kind: 'block', index: 0, title: '站台微光' });
    expect(segs[2]).toEqual({ kind: 'text', text: '第二段抬头看钟。' });
    expect(stripImageBlocks(raw)).toBe('第一段走过站台。\n\n第二段抬头看钟。');
  });

  it('weaves anchored images after matched paragraph with 12-char suffix fallback and keeps unanchored leftover', () => {
    const story = [
      '夜雨敲打着老旧窗棂，屋里只有一盏台灯亮着。',
      '她缓缓推开木门，湿冷的空气涌了进来。',
      '远处传来最后一班电车的铃声。',
    ].join('\n');

    const img1: StubRecord = { id: 'img-1', anchor: '屋里只有一盏台灯亮着。', block: null };
    const img2: StubRecord = { id: 'img-2', anchor: '前面改过推开木门，湿冷的空气涌了进来。', block: null };
    const unanchored: StubRecord = { id: 'img-3', anchor: null, block: null };
    const unmatched: StubRecord = { id: 'img-4', anchor: '不存在的句子完全找不到', block: null };

    const { pieces, leftover } = weaveAnchoredIllustrations(story, [img1, img2, unanchored, unmatched]);
    expect(pieces).toEqual([
      { kind: 'text', text: '夜雨敲打着老旧窗棂，屋里只有一盏台灯亮着。' },
      { kind: 'image', record: img1 },
      { kind: 'text', text: '她缓缓推开木门，湿冷的空气涌了进来。' },
      { kind: 'image', record: img2 },
      { kind: 'text', text: '远处传来最后一班电车的铃声。' },
    ]);
    expect(leftover).toEqual([unanchored, unmatched]);
  });

  it('places block-indexed images into inline image### slots', () => {
    const story = '开场描写。\n\n【相遇】\nimage###\nScene Composition: 1girl;\n###\n尾声描写。';
    const blockImg: StubRecord = { id: 'img-blk', block: 0, anchor: null };
    const { pieces, leftover } = weaveAnchoredIllustrations(story, [blockImg]);
    expect(pieces).toEqual([
      { kind: 'text', text: '开场描写。' },
      { kind: 'image', record: blockImg },
      { kind: 'text', text: '尾声描写。' },
    ]);
    expect(leftover).toEqual([]);
  });
});
