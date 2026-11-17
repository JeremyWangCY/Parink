import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { StatusLight } from './StatusLight';

describe('StatusLight 状态灯', () => {
  it('蓝灯 / 绿灯都有明确文字，不只靠颜色', () => {
    expect(renderToStaticMarkup(<StatusLight light="blue" />)).toContain('蓝灯·常驻');
    expect(renderToStaticMarkup(<StatusLight light="green" />)).toContain('绿灯·触发');
    expect(renderToStaticMarkup(<StatusLight light="off" />)).toContain('不注入世界书');
  });

  it('给了 onClick 就渲染成按钮，并把当前状态放进 aria-label', () => {
    const html = renderToStaticMarkup(<StatusLight light="green" onClick={() => undefined} />);
    expect(html).toContain('<button');
    expect(html).toContain('当前绿灯·触发，点击切换');
  });
});
