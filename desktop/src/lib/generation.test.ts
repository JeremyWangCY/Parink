import { describe, expect, it } from 'vitest';
import { generationReducer, shouldAutoScroll, swipeCount } from './generation';
import type { GenerationEvent } from '../types';

const running: GenerationEvent = { chatId: 'c', generationId: 'g1', phase: 'running', text: 'old', error: null };

describe('generation reducer', () => {
  it('ignores stale streams', () => {
    const state = generationReducer(null, running)!;
    expect(generationReducer(state, { ...running, generationId: 'g2', text: 'new' })?.text).toBe('old');
  });
  it('keeps partial text on an error snapshot', () => {
    const state = generationReducer(null, running)!;
    const next = generationReducer(state, { ...running, phase: 'error', text: '', error: 'network' })!;
    expect(next.text).toBe('old');
    expect(next.error).toBe('network');
  });
  it('counts only valid swipe arrays', () => {
    expect(swipeCount('[{"content":"a"},{"content":"b"}]')).toBe(2);
    expect(swipeCount('broken')).toBe(1);
  });
  it('does not pull a reading user to the bottom', () => {
    expect(shouldAutoScroll(20)).toBe(true);
    expect(shouldAutoScroll(500)).toBe(false);
  });
});
