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
