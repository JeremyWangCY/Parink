import { describe, expect, it } from 'vitest';
import { isImeEnter, isSubmitEnter } from './ime';

type KeyEvent = Parameters<typeof isImeEnter>[0];

function keyEvent({ key = 'Enter', isComposing = false, keyCode = 13 }: { key?: string; isComposing?: boolean; keyCode?: number } = {}) {
  return {
    key,
    keyCode,
    nativeEvent: { isComposing, keyCode },
  } as unknown as KeyEvent;
}

describe('isImeEnter', () => {
  it('组词中的 Enter 判定为选字', () => {
    expect(isImeEnter(keyEvent({ isComposing: true }))).toBe(true);
  });

  it('keyCode 229（Safari 与部分输入法）判定为选字', () => {
    expect(isImeEnter(keyEvent({ keyCode: 229 }))).toBe(true);
    expect(isImeEnter({ key: 'Enter', keyCode: 229, nativeEvent: { isComposing: false, keyCode: 13 } } as unknown as KeyEvent)).toBe(true);
  });

  it('普通 Enter 不是选字', () => {
    expect(isImeEnter(keyEvent())).toBe(false);
  });
});

describe('isSubmitEnter', () => {
  it('普通 Enter 触发提交', () => {
    expect(isSubmitEnter(keyEvent())).toBe(true);
  });

  it('组词中的 Enter 不触发提交', () => {
    expect(isSubmitEnter(keyEvent({ isComposing: true }))).toBe(false);
  });

  it('非 Enter 键不触发提交', () => {
    expect(isSubmitEnter(keyEvent({ key: 'a' }))).toBe(false);
  });
});
