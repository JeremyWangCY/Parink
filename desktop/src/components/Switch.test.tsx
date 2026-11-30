import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Switch } from './Switch';
import { installMiniDom } from '../test/setupDom';


describe('Switch 统一开关控件', () => {
  afterEach(() => {
    delete (globalThis as any).window;
    delete (globalThis as any).document;
  });

  it('渲染为 role="switch" 按钮，不再包含原生 checkbox', () => {
    const onHtml = renderToStaticMarkup(<Switch checked={true} label="流式输出" onChange={() => undefined} />);
    expect(onHtml).toContain('role="switch"');
    expect(onHtml).toContain('aria-checked="true"');
    expect(onHtml).toContain('aria-label="流式输出"');
    expect(onHtml).not.toContain('type="checkbox"');

    const offHtml = renderToStaticMarkup(<Switch checked={false} label="流式输出" onChange={() => undefined} />);
    expect(offHtml).toContain('aria-checked="false"');
  });

  it('点击可切换布尔状态，禁用时不会触发 onChange', () => {
    const { doc, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const onChange = vi.fn();

    act(() => {
      root.render(<Switch checked={false} label="启用审稿" onChange={onChange} />);
    });
    const btn = container.querySelector('[role="switch"]');
    expect(btn.getAttribute('aria-checked')).toBe('false');

    act(() => {
      btn.click();
    });
    expect(onChange).toHaveBeenCalledWith(true);

    act(() => {
      root.render(<Switch checked={true} label="启用审稿" disabled onChange={onChange} />);
    });
    expect(btn.getAttribute('aria-checked')).toBe('true');
    act(() => {
      btn.click();
    });
    expect(onChange).toHaveBeenCalledTimes(1);

    act(() => {
      root.unmount();
    });
  });
});
