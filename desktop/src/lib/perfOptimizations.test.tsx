import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { hashHtmlSignature } from '../components/CardFrame';
import { WorldEntryFields } from '../components/WorldEntryFields';
import {
  evaluateSwipeGesture,
  SWIPE_DX_DY_RATIO,
  SWIPE_MIN_DX,
  SWIPE_SCROLL_COOLDOWN_MS,
} from './swipeGuard';

describe('Performance & UX optimizations', () => {
  it('computes deterministic HTML content signatures for CardFrame caching', () => {
    const a = hashHtmlSignature('<div class="status">HP: 100</div>');
    const b = hashHtmlSignature('<div class="status">HP: 100</div>');
    const c = hashHtmlSignature('<div class="status">HP: 95</div>');
    expect(a).toBe(b);
    expect(a).not.toBe(c);
  });

  it('guards mobile horizontal swipes against accidental triggers during vertical scrolling', () => {
    // 刚结束纵向滚动 180ms 内必须拦截
    expect(evaluateSwipeGesture({ dx: -90, dy: 4, msSinceVerticalScroll: SWIPE_SCROLL_COOLDOWN_MS - 1 })).toBeNull();
    // 水平位移不足 60px 拦截
    expect(evaluateSwipeGesture({ dx: SWIPE_MIN_DX - 1, dy: 0, msSinceVerticalScroll: 500 })).toBeNull();
    // 斜滑（dx / dy < 1.8）拦截
    expect(evaluateSwipeGesture({ dx: 70, dy: Math.ceil(70 / SWIPE_DX_DY_RATIO) + 5, msSinceVerticalScroll: 500 })).toBeNull();
    // 明确左滑 / 右滑放行
    expect(evaluateSwipeGesture({ dx: -80, dy: 12, msSinceVerticalScroll: 300 })).toBe('left');
    expect(evaluateSwipeGesture({ dx: 85, dy: -10, msSinceVerticalScroll: 300 })).toBe('right');
  });

  it('renders WorldEntryFields in slim mode with advanced trigger fields folded by default', () => {
    const html = renderToStaticMarkup(
      <WorldEntryFields
        entry={{
          id: 1,
          keys: ['茶馆'],
          secondaryKeys: ['暗格'],
          comment: '茶馆设定',
          content: '老茶馆在雨夜亮起一盏煤油灯。',
          constant: false,
          selective: true,
          insertionOrder: 120,
          enabled: true,
          position: 'depth',
          raw: { extensions: { depth: 4, role: 0, sticky: 2 } },
        }}
        onPatch={vi.fn()}
      />,
    );
    // 核心字段默认可见
    expect(html).toContain('备注名');
    expect(html).toContain('主关键词');
    expect(html).toContain('高级触发');
    // 高级字段默认折叠不占 DOM
    expect(html).not.toContain('次关键词（逗号分隔）');
    expect(html).not.toContain('扫描深度');
    // 非默认高级项数量角标（secondaryKeys + selective + insertionOrder + sticky = 4）
    expect(html).toContain('world-advanced-badge');
  });
});
