import { describe, expect, it } from 'vitest';
import type { CharacterCard } from '../types';
import { displayText, splitDisplaySegments } from './regex';

function cardWithRegex(scripts: unknown[]): CharacterCard {
  return {
    raw: {},
    spec: 'chara_card_v2',
    name: '艾琳',
    description: '',
    personality: '',
    scenario: '',
    firstMes: '',
    mesExample: '',
    systemPrompt: '',
    postHistoryInstructions: '',
    creatorNotes: '',
    creator: '',
    characterVersion: '',
    tags: [],
    alternateGreetings: [],
    book: null,
    extensions: { regex_scripts: scripts },
  };
}

describe('regex & display segments', () => {
  it('honors maxDepth = 0, scopes trimStrings to captures, and expands macros', () => {
    const card = cardWithRegex([
      {
        findRegex: '/\\[LOG:([^\\]]+)\\]/g',
        replaceString: '【{{char}}->$1】',
        trimStrings: ['DEBUG:'],
        placement: [2],
        maxDepth: 0,
      },
    ]);
    const latest = displayText(card, '前文 [LOG:DEBUG:hello] DEBUG:keep', 2, 0, {
      userName: '旅人',
      charName: '艾琳',
    });
    expect(latest).toBe('前文 【艾琳->hello】 DEBUG:keep');

    const older = displayText(card, '前文 [LOG:DEBUG:hello]', 2, 1, {
      userName: '旅人',
      charName: '艾琳',
    });
    expect(older).toBe('前文 [LOG:DEBUG:hello]');
  });

  it('splits fenced html, merges adjacent inline html blocks, and strips custom tags', () => {
    const input = [
      '<!-- secret comment -->',
      '第一段<tucao>悄悄话</tucao>文本。',
      '<style>.card{color:red}</style>',
      '<div class="card">状态栏</div>',
      '中间正文。',
      '```html',
      '<section>面板</section>',
      '```',
    ].join('\n');

    const segs = splitDisplaySegments(input);
    expect(segs).toEqual([
      { kind: 'text', text: '第一段悄悄话文本。' },
      { kind: 'html', html: '<style>.card{color:red}</style>\n\n<div class="card">状态栏</div>\n' },
      { kind: 'text', text: '中间正文。' },
      { kind: 'html', html: '<section>面板</section>\n' },
    ]);
  });

  it('closes fenced html when lookahead regex leaves trailing custom closing tags and CRLF', () => {
    const input = [
      '双方互报姓名后。',
      '',
      '```',
      '<!DOCTYPE html><html><head><title>BGM 播放器</title></head><body><div>bgm</div></body></html>',
      '```</BGM>',
      '<div class="status-panel"><span>状态栏</span></div>',
    ].join('\r\n');

    const segs = splitDisplaySegments(input);
    expect(segs.map((s) => s.kind)).toEqual(['text', 'html', 'html']);
    expect(segs[0]).toEqual({ kind: 'text', text: '双方互报姓名后。' });
    expect(segs[1].kind === 'html' && segs[1].html).toContain('BGM 播放器');
    expect(segs[2].kind === 'html' && segs[2].html).toContain('status-panel');
  });
});
