import type { KeyboardEvent } from 'react';

/**
 * 输入法组词中的 Enter 只是「选字」，不能当成提交（走查 P1-3）。
 *
 * - Chromium / Firefox：组词时 `isComposing` 为 true
 * - Safari 与部分中文输入法：`keyCode` 退化为 229
 */
export function isImeEnter(event: KeyboardEvent<HTMLElement>): boolean {
  const native = event.nativeEvent as unknown as { isComposing?: boolean; keyCode?: number } | undefined;
  return native?.isComposing === true || native?.keyCode === 229 || event.keyCode === 229;
}

/** Enter 提交，且排除输入法选字。 */
export function isSubmitEnter(event: KeyboardEvent<HTMLElement>): boolean {
  return event.key === 'Enter' && !isImeEnter(event);
}
