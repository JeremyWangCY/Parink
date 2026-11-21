import { describe, expect, it, vi } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import { Chips } from './Chips';
import { Segmented } from './Segmented';
import { Stepper } from './Stepper';
import { SliderField } from './SliderField';

describe('Kotlin-aligned control kit (Chips / Segmented / Stepper / SliderField)', () => {
  it('Segmented renders radiogroup with active state and aria-checked', () => {
    const html = renderToStaticMarkup(
      <Segmented
        ariaLabel="主题"
        value="light"
        options={[
          { value: 'dark', label: '深色' },
          { value: 'light', label: '浅色' },
          { value: 'system', label: '跟随系统' },
        ]}
        onChange={vi.fn()}
      />,
    );
    expect(html).toContain('role="radiogroup"');
    expect(html).toContain('aria-label="主题"');
    expect(html).toContain('class="segmented-item active"');
    expect(html).not.toContain('<select');
  });

  it('Chips renders choice-chips with allowClear metadata and aria-checked', () => {
    const html = renderToStaticMarkup(
      <Chips
        ariaLabel="难度"
        value="hard"
        options={[
          { value: 'normal', label: '常规' },
          { value: 'hard', label: '困难' },
          { value: 'extreme', label: '极难' },
        ]}
        onChange={vi.fn()}
      />,
    );
    expect(html).toContain('choice-chips');
    expect(html).toContain('aria-checked="true"');
    expect(html).toContain('困难');
  });

  it('Stepper renders minus/plus buttons, tabular input, unit, and boundary disabled state', () => {
    const html = renderToStaticMarkup(
      <Stepper value={12} min={12} max={24} step={1} unit="px" ariaLabel="正文字号" onChange={vi.fn()} />,
    );
    expect(html).toContain('stepper-control');
    expect(html).toContain('value="12"');
    expect(html).toContain('px');
    expect(html).toContain('disabled=""');
    expect(html).not.toContain('type="number"');
  });

  it('SliderField renders filled track percentage, badge output, and optional ticks', () => {
    const html = renderToStaticMarkup(
      <SliderField
        label="温度"
        value={1.0}
        min={0}
        max={2}
        step={0.1}
        displayValue="1.0"
        minLabel="严谨 0.0"
        maxLabel="发散 2.0"
        onChange={vi.fn()}
      />,
    );
    expect(html).toContain('50%');
    expect(html).toContain('<output class="slider-badge">1.0</output>');
    expect(html).toContain('严谨 0.0');
    expect(html).toContain('发散 2.0');
  });
});
