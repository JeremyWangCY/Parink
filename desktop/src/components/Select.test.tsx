import { act, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  edgeSelectableIndex,
  initialActiveIndex,
  nextSelectableIndex,
  Select,
  type SelectOption,
} from './Select';
import { installMiniDom } from '../test/setupDom';


const sampleOptions: SelectOption[] = [
  { value: 'openai', label: 'OpenAI 兼容' },
  { value: 'claude', label: 'Claude', disabled: true },
  { value: 'gemini', label: 'Gemini' },
];

describe('Select 统一应用内下拉选择器', () => {
  afterEach(() => {
    delete (globalThis as any).window;
    delete (globalThis as any).document;
    delete (globalThis as any).CSS;
  });

  it('渲染为带 ARIA 的组合框按钮，不使用原生 <select>', () => {
    const html = renderToStaticMarkup(
      <Select value="openai" options={sampleOptions} ariaLabel="协议" onChange={() => undefined} />,
    );
    expect(html).toContain('role="combobox"');
    expect(html).toContain('aria-haspopup="listbox"');
    expect(html).toContain('aria-expanded="false"');
    expect(html).toContain('aria-label="协议"');
    expect(html).toContain('OpenAI 兼容');
    expect(html).not.toContain('<select');
  });

  it('纯导航辅助函数跳过禁用项并支持循环与首尾跳转', () => {
    expect(initialActiveIndex(sampleOptions, 'claude')).toBe(0);
    expect(initialActiveIndex(sampleOptions, 'gemini')).toBe(2);
    expect(nextSelectableIndex(sampleOptions, 0, 1)).toBe(2);
    expect(nextSelectableIndex(sampleOptions, 2, 1)).toBe(0);
    expect(nextSelectableIndex(sampleOptions, 0, -1)).toBe(2);
    expect(edgeSelectableIndex(sampleOptions, 'start')).toBe(0);
    expect(edgeSelectableIndex(sampleOptions, 'end')).toBe(2);
  });

  it('点击展开浮层、选择值并关闭，点外部取消关闭', () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    const outside = doc.createElement('div');
    body.appendChild(container);
    body.appendChild(outside);
    const root = createRoot(container);
    const onChange = vi.fn();

    function Harness() {
      const [val, setVal] = useState('openai');
      return (
        <Select
          value={val}
          options={sampleOptions}
          ariaLabel="协议"
          onChange={(next) => {
            setVal(next);
            onChange(next);
          }}
        />
      );
    }

    act(() => { root.render(<Harness />); });
    const trigger = container.querySelector('[role="combobox"]');
    expect(trigger.getAttribute('aria-expanded')).toBe('false');

    // 点击打开
    act(() => { trigger.click(); });
    expect(trigger.getAttribute('aria-expanded')).toBe('true');
    const listbox = doc.querySelector('[role="listbox"]');
    expect(listbox).not.toBeNull();
    const opts = doc.querySelectorAll('[role="option"]');
    expect(opts.length).toBe(3);

    // 点外部关闭，不触发 onChange
    act(() => {
      doc.dispatchEvent({ type: 'mousedown', target: outside });
    });
    expect(trigger.getAttribute('aria-expanded')).toBe('false');
    expect(doc.querySelector('[role="listbox"]')).toBeNull();
    expect(onChange).not.toHaveBeenCalled();

    // 再次打开并点击第 3 项 (Gemini)
    act(() => { trigger.click(); });
    const geminiOpt = doc.querySelectorAll('[role="option"]')[2];
    act(() => { geminiOpt.click(); });
    expect(onChange).toHaveBeenCalledWith('gemini');
    expect(trigger.getAttribute('aria-expanded')).toBe('false');
    expect(trigger.textContent).toContain('Gemini');
    expect(doc.activeElement === trigger).toBe(true);

    act(() => { root.unmount(); });
  });

  it('支持键盘 ArrowDown / ArrowUp / Home / End / Enter / Escape 导航', () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onChange = vi.fn();

    function Harness() {
      const [val, setVal] = useState('openai');
      return (
        <Select
          value={val}
          options={sampleOptions}
          ariaLabel="协议"
          onChange={(next) => {
            setVal(next);
            onChange(next);
          }}
        />
      );
    }

    act(() => { root.render(<Harness />); });
    const trigger = container.querySelector('[role="combobox"]');

    // ArrowDown 打开并聚焦 listbox
    act(() => {
      trigger.dispatchEvent({ type: 'keydown', key: 'ArrowDown', bubbles: true });
    });
    expect(trigger.getAttribute('aria-expanded')).toBe('true');
    let listbox = doc.querySelector('[role="listbox"]');
    expect(doc.activeElement).toBe(listbox);

    // ArrowDown 跳过禁用的 claude 到 index 2 (gemini)，再按 Escape 取消不改值
    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: 'ArrowDown', bubbles: true });
    });
    expect(listbox.getAttribute('aria-activedescendant')).toContain('-2');

    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: 'Escape', bubbles: true });
    });
    expect(trigger.getAttribute('aria-expanded')).toBe('false');
    expect(onChange).not.toHaveBeenCalled();
    expect(doc.activeElement === trigger).toBe(true);

    // ArrowUp 打开，End 跳到末尾并 Enter 确认选中
    act(() => {
      trigger.dispatchEvent({ type: 'keydown', key: 'ArrowUp', bubbles: true });
    });
    listbox = doc.querySelector('[role="listbox"]');
    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: 'End', bubbles: true });
    });
    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: 'Enter', bubbles: true });
    });
    expect(onChange).toHaveBeenCalledWith('gemini');
    expect(trigger.getAttribute('aria-expanded')).toBe('false');
    expect(doc.activeElement === trigger).toBe(true);

    // 再次打开并用 Home + Space 选中第一项 (OpenAI 兼容)
    act(() => { trigger.click(); });
    listbox = doc.querySelector('[role="listbox"]');
    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: 'Home', bubbles: true });
    });
    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: ' ', bubbles: true });
    });
    expect(onChange).toHaveBeenCalledWith('openai');
    expect(trigger.getAttribute('aria-expanded')).toBe('false');

    // 再次打开并按 Tab 关闭
    act(() => { trigger.click(); });
    listbox = doc.querySelector('[role="listbox"]');
    act(() => {
      listbox.dispatchEvent({ type: 'keydown', key: 'Tab', bubbles: true });
    });
    expect(trigger.getAttribute('aria-expanded')).toBe('false');

    act(() => { root.unmount(); });
  });
});
