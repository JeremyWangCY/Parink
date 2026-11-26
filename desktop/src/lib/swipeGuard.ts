/**
 * 移动端横向滑动防误触手势保护（Swipe Guard）。
 *
 * 三个硬门槛防止纵向快速滑读长文时斜滑误触：
 * 1. 水平位移 |dx| >= 60px
 * 2. 水平/垂直位移比 |dx| / max(|dy|, 1) >= 1.8
 * 3. 刚结束纵向滚动 180ms 内忽略横向滑动
 */

export const SWIPE_MIN_DX = 60;
export const SWIPE_DX_DY_RATIO = 1.8;
export const SWIPE_SCROLL_COOLDOWN_MS = 180;

export interface SwipeGestureInput {
  dx: number;
  dy: number;
  msSinceVerticalScroll: number;
}

export function evaluateSwipeGesture({
  dx,
  dy,
  msSinceVerticalScroll,
}: SwipeGestureInput): 'left' | 'right' | null {
  if (msSinceVerticalScroll < SWIPE_SCROLL_COOLDOWN_MS) return null;
  const absX = Math.abs(dx);
  const absY = Math.abs(dy);
  if (absX < SWIPE_MIN_DX) return null;
  if (absX / Math.max(absY, 1) < SWIPE_DX_DY_RATIO) return null;
  return dx < 0 ? 'left' : 'right';
}
