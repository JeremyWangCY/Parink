import { describe, expect, it } from 'vitest';
import { parseReplyTags } from './tags';

describe('parseReplyTags', () => {
  it('extracts <content> block and merges outside scattered text to the end', () => {
    const raw = '<status>体力 12/20</status><content>她推开木门，冷风灌了进来。</content>门外是连绵的雨夜。';
    const tags = parseReplyTags(raw);
    expect(tags.status).toBe('体力 12/20');
    expect(tags.content).toBe('她推开木门，冷风灌了进来。\n\n门外是连绵的雨夜。');
  });

  it('joins multiple closed <content> blocks in order', () => {
    const tags = parseReplyTags('<content>第一段。</content><content>第二段。</content>');
    expect(tags.content).toBe('第一段。\n\n第二段。');
  });

  it('parses options with numbered/dash/star prefixes and <option> subtags', () => {
    const raw = [
      '<options>',
      '1. 推门进屋',
      '- 转身离开',
      '* 大声呼喊',
      '<option>爬上屋顶</option>',
      '2、查看角落的木箱',
      '</options>',
    ].join('\n');
    const tags = parseReplyTags(raw);
    expect(tags.options).toEqual(['推门进屋', '转身离开', '大声呼喊', '爬上屋顶', '查看角落的木箱']);
  });

  it('keeps inline <option> siblings on the same line', () => {
    const tags = parseReplyTags('<options><option>坐下吃饭</option><option>继续赶路</option></options>');
    expect(tags.options).toEqual(['坐下吃饭', '继续赶路']);
  });

  it('takes the first closed block for status/recap/think/plan', () => {
    const raw = [
      '<think>先想 A，再想 B。</think>',
      '<plan>走主线，先去酒馆。</plan>',
      '<recap>上一轮众人在酒馆碰面。</recap>',
      '<status>HP 30 / MP 8</status>',
      '正文……',
      '<think>这段思考应被忽略。</think>',
    ].join('\n');
    const tags = parseReplyTags(raw);
    expect(tags.think).toBe('先想 A，再想 B。');
    expect(tags.plan).toBe('走主线，先去酒馆。');
    expect(tags.recap).toBe('上一轮众人在酒馆碰面。');
    expect(tags.status).toBe('HP 30 / MP 8');
  });

  it('degrades an unclosed tag to plain text inside content', () => {
    const tags = parseReplyTags('<content>她沉默了片刻。</content><think>这段思考还没写完');
    expect(tags.think).toBeNull();
    expect(tags.content).toContain('她沉默了片刻。');
    expect(tags.content).toContain('这段思考还没写完');
  });

  it('falls back to the whole raw text when there are no tags', () => {
    const raw = '这就是一段普通的小说正文，没有任何结构化标签。';
    const tags = parseReplyTags(raw);
    expect(tags.content).toBe(raw);
    expect(tags.options).toEqual([]);
    expect(tags.status).toBeNull();
    expect(tags.recap).toBeNull();
    expect(tags.think).toBeNull();
    expect(tags.plan).toBeNull();
  });

  it('recognizes legacy aliases such as <game> and <choice>', () => {
    const tags = parseReplyTags('<game>正文用旧标签包裹。</game><choice>旧写法选项一</choice>');
    expect(tags.content).toBe('正文用旧标签包裹。');
    expect(tags.options).toEqual(['旧写法选项一']);
  });

  it('recognizes Parink plural canonical tags <contents>/<thinkings>/<plans>/<summarys> and <game_content>', () => {
    const tags = parseReplyTags([
      '<thinkings>先理清角色动机。</thinkings>',
      '<plans>第一幕先冲突再停顿。</plans>',
      '<contents>雨声敲打着旧校舍的玻璃。</contents>',
      '<summarys>主角在三楼见到了社长。</summarys>',
    ].join('\n'));
    expect(tags.think).toBe('先理清角色动机。');
    expect(tags.plan).toBe('第一幕先冲突再停顿。');
    expect(tags.content).toBe('雨声敲打着旧校舍的玻璃。');
    expect(tags.recap).toBe('主角在三楼见到了社长。');

    const gc = parseReplyTags('<game_content>预设正文。</game_content>');
    expect(gc.content).toBe('预设正文。');
  });

  it('preserves HTML <details><summary>…</summary>…</details> without misclassifying <summary> as recap', () => {
    const raw = [
      '正文内容。',
      '<summarys>本轮前情提要。</summarys>',
      '<details><summary>小猫之神的留言</summary>\n喵呜~ 这里是彩蛋。\n</details>',
    ].join('\n\n');
    const tags = parseReplyTags(raw);
    expect(tags.recap).toBe('本轮前情提要。');
    expect(tags.content).toContain('<details><summary>小猫之神的留言</summary>');
    expect(tags.content).toContain('喵呜~ 这里是彩蛋。');
  });

  it('strips UpdateVariable, JSONPatch, and tableEdit instruction blocks inside and outside contents', () => {
    const raw = '<contents>雨声淅沥。<UpdateVariable>{"hp":90}</UpdateVariable><JSONPatch>[{"op":"replace"}]</JSONPatch>她推开了门。</contents><tableEdit>UPDATE x SET y=1</tableEdit>';
    const parsed = parseReplyTags(raw);
    expect(parsed.content).toBe('雨声淅沥。她推开了门。');
  });
});
