import { act, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { MultiSelect, type MultiSelectOption } from './MultiSelect';
import { installMiniDom } from '../test/setupDom';


describe('MultiSelect 统一多选控件', () => {
  afterEach(() => {
    delete (globalThis as any).window;
    delete (globalThis as any).document;
  });

  it('渲染为 aria-multiselectable="true" 的 listbox，且不包含原生 checkbox', () => {
    const html = renderToStaticMarkup(
      <MultiSelect
        ariaLabel="导出分类"
        values={['settings', 'cards']}
        options={[
          { value: 'settings', label: '设置', description: '全局配置' },
          { value: 'texts', label: '文本', description: '对话记录' },
          { value: 'cards', label: '角色卡', disabled: true },
        ]}
        onChange={() => undefined}
      />,
    );
    expect(html).toContain('role="listbox"');
    expect(html).toContain('aria-multiselectable="true"');
    expect(html).toContain('aria-label="导出分类"');
    expect(html).toContain('role="option"');
    expect(html).toContain('aria-selected="true"');
    expect(html).toContain('aria-disabled="true"');
    expect(html).not.toContain('type="checkbox"');
  });

  it('支持点击、方向键/Home/End 导航、Enter/Space 切换，并跳过禁用项', () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onDelete = vi.fn();

    function Harness() {
      const [values, setValues] = useState<string[]>(['primary']);
      const options: MultiSelectOption[] = [
        { value: 'primary', label: '主世界书', disabled: true },
        { value: 'lore', label: '城市设定', action: <button type="button" className="del-btn" onClick={onDelete}>删除</button> },
        { value: 'magic', label: '魔法规则' },
      ];
      return <MultiSelect ariaLabel="世界书" values={values} options={options} onChange={(next) => setValues(next)} />;
    }

    act(() => { root.render(<Harness />); });
    const opts = container.querySelectorAll('[role="option"]');
    expect(opts).toHaveLength(3);
    expect(opts[0].getAttribute('aria-selected')).toBe('true');
    expect(opts[1].getAttribute('aria-selected')).toBe('false');

    // 点击禁用项不会取消选中
    act(() => { opts[0].click(); });
    expect(opts[0].getAttribute('aria-selected')).toBe('true');

    // 点击第 2 项选中
    act(() => { opts[1].click(); });
    expect(opts[1].getAttribute('aria-selected')).toBe('true');

    // 点击同行 action 按钮不会影响 option 选中状态
    act(() => { container.querySelector('.del-btn').click(); });
    expect(onDelete).toHaveBeenCalledTimes(1);
    expect(opts[1].getAttribute('aria-selected')).toBe('true');

    // 键盘导航：从第 2 项 ArrowDown -> 第 3 项，Space 选中；ArrowDown 跳过禁用的第 1 项回到第 2 项
    act(() => {
      opts[1].focus();
      opts[1].dispatchEvent({ type: 'keydown', key: 'ArrowDown', bubbles: true });
    });
    expect(doc.activeElement).toBe(opts[2]);

    act(() => {
      opts[2].dispatchEvent({ type: 'keydown', key: ' ', bubbles: true });
    });
    expect(opts[2].getAttribute('aria-selected')).toBe('true');

    act(() => {
      opts[2].dispatchEvent({ type: 'keydown', key: 'ArrowDown', bubbles: true });
    });
    expect(doc.activeElement).toBe(opts[1]);

    act(() => {
      opts[1].dispatchEvent({ type: 'keydown', key: 'Enter', bubbles: true });
    });
    expect(opts[1].getAttribute('aria-selected')).toBe('false');

    act(() => {
      opts[1].dispatchEvent({ type: 'keydown', key: 'End', bubbles: true });
    });
    expect(doc.activeElement).toBe(opts[2]);

    act(() => {
      opts[2].dispatchEvent({ type: 'keydown', key: 'Home', bubbles: true });
    });
    expect(doc.activeElement).toBe(opts[1]);

    act(() => { root.unmount(); });
  });
});
