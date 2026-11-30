import { act, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Stepper } from './Stepper';
import { installMiniDom } from '../test/setupDom';


describe('Stepper 聚焦草稿输入与边界钳制', () => {
  afterEach(() => {
    delete (globalThis as any).window;
    delete (globalThis as any).document;
  });

  it('min > 0 时允许清空与分步键入两位数，Enter/onBlur 统一钳制提交，Escape 恢复原值', () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onChange = vi.fn();

    function Harness() {
      const [val, setVal] = useState(16);
      return (
        <Stepper
          value={val}
          min={12}
          max={24}
          step={1}
          unit="px"
          ariaLabel="正文字号"
          onChange={(next) => {
            setVal(next);
            onChange(next);
          }}
        />
      );
    }

    act(() => { root.render(<Harness />); });
    const input = container.querySelector('input');
    const setInput = (nextValue: string) => {
      const protoDesc = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(input), 'value');
      act(() => {
        if (protoDesc?.set) protoDesc.set.call(input, nextValue);
        else input.value = nextValue;
        input.dispatchEvent({ type: 'input', bubbles: true, target: input });
        input.dispatchEvent({ type: 'keyup', bubbles: true, target: input });
        input.dispatchEvent({ type: 'change', bubbles: true, target: input });
      });
    };
    expect(input.value).toBe('16');

    // 聚焦后清空，输入 2 → 20，期间不被 min=12 抢跑钳制，也未提交
    act(() => {
      input.dispatchEvent({ type: 'focusin', bubbles: true, target: input });
    });
    setInput('');
    expect(input.value).toBe('');
    expect(onChange).not.toHaveBeenCalled();

    setInput('2');
    expect(input.value).toBe('2');
    expect(onChange).not.toHaveBeenCalled();

    setInput('20');
    expect(input.value).toBe('20');

    // Enter 提交 20
    act(() => {
      input.dispatchEvent({ type: 'keydown', key: 'Enter', bubbles: true, target: input });
    });
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith(20);
    expect(input.value).toBe('20');

    // 输入超界值 99 后 Escape 取消，恢复 20 且不触发 onChange
    act(() => {
      input.dispatchEvent({ type: 'focusin', bubbles: true, target: input });
    });
    setInput('99');
    expect(input.value).toBe('99');
    act(() => {
      input.dispatchEvent({ type: 'keydown', key: 'Escape', bubbles: true, target: input });
    });
    expect(input.value).toBe('20');
    expect(onChange).toHaveBeenCalledTimes(1);

    // 清空后直接失焦，恢复 20 且不触发 onChange
    act(() => {
      input.dispatchEvent({ type: 'focusin', bubbles: true, target: input });
    });
    setInput('');
    act(() => {
      input.dispatchEvent({ type: 'focusout', bubbles: true, target: input });
    });
    expect(input.value).toBe('20');
    expect(onChange).toHaveBeenCalledTimes(1);

    // 输入超界值 99 后失焦，钳制到 max=24 并提交
    act(() => {
      input.dispatchEvent({ type: 'focusin', bubbles: true, target: input });
    });
    setInput('99');
    act(() => {
      input.dispatchEvent({ type: 'focusout', bubbles: true, target: input });
    });
    expect(onChange).toHaveBeenCalledTimes(2);
    expect(onChange).toHaveBeenLastCalledWith(24);
    expect(input.value).toBe('24');

    act(() => { root.unmount(); });
  });
});
