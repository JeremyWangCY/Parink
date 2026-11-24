import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { StatusLight } from './StatusLight';

describe('StatusLight 状态灯', () => {
  it('常驻 / 触发用颜色图标配合语义词，不写蓝灯绿灯字样', () => {
    const blue = renderToStaticMarkup(<StatusLight light="blue" />);
    const green = renderToStaticMarkup(<StatusLight light="green" />);
    expect(blue).toContain('常驻');
    expect(blue).not.toContain('蓝灯');
    expect(green).toContain('触发');
    expect(green).not.toContain('绿灯');
    expect(renderToStaticMarkup(<StatusLight light="off" />)).toContain('不注入世界书');
  });

  it('iconOnly 只显示灯点图标并保留 aria-label', () => {
    const html = renderToStaticMarkup(<StatusLight iconOnly light="blue" />);
    expect(html).toContain('light-icon-only');
    expect(html).toContain('aria-label="常驻"');
    expect(html).not.toContain('light-text');
  });

  it('给了 onClick 就渲染成按钮，并把当前状态放进 aria-label', () => {
    const html = renderToStaticMarkup(<StatusLight light="green" onClick={() => undefined} />);
    expect(html).toContain('<button');
    expect(html).toContain('当前触发，点击切换');
  });
});
