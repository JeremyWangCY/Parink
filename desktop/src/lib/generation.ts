import type { GenerationEvent } from '../types';

export interface GenerationState extends GenerationEvent {
  updatedAt: number;
}

export function generationReducer(state: GenerationState | null, event: GenerationEvent): GenerationState | null {
  if (state && state.chatId === event.chatId && state.generationId !== event.generationId) {
    if (state.phase === 'running' && event.phase !== 'running') return state;
    if (state.phase === 'running' && event.phase === 'running') return state;
  }
  if (!event.text && state?.text) return { ...state, ...event, text: state.text, updatedAt: Date.now() };
  return { ...event, updatedAt: Date.now() };
}

export function swipeCount(swipes: string | null): number {
  if (!swipes) return 1;
  try {
    const parsed: unknown = JSON.parse(swipes);
    return Array.isArray(parsed) && parsed.length > 0 ? parsed.length : 1;
  } catch { return 1; }
}

export function shouldAutoScroll(distanceFromBottom: number): boolean {
  return distanceFromBottom < 120;
}

/**
 * 计算滚动后是否继续保持「贴底」。
 *
 * 程序化滚动（打开对话自动贴底、生成中跟随）自身会产生一串中间的 scroll 事件，
 * 动画途中 distanceFromBottom 可能远大于阈值。若把这些中间态当成用户主动上滑，
 * 贴底标记会被翻掉；随后楼层图片/脚本层把正文撑高，视图就停在半空，
 * 最后一条消息被输入区盖住（2026-12-04 移动端实测：缺口 98px）。
 */
export function nextAutoScroll(distanceFromBottom: number, programmatic: boolean): boolean {
  if (programmatic) return true;
  return shouldAutoScroll(distanceFromBottom);
}
