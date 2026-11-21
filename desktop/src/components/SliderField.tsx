interface Props {
  label?: string;
  value: number;
  min: number;
  max: number;
  step?: number;
  displayValue?: string;
  minLabel?: string;
  maxLabel?: string;
  ariaLabel?: string;
  disabled?: boolean;
  onChange: (value: number) => void;
}

/**
 * 带进度填充轨与等宽实时读数徽章的滑块控件（对齐 Kotlin `Slider` + 桌面端精细微调）。
 */
export function SliderField({
  label,
  value,
  min,
  max,
  step = 1,
  displayValue,
  minLabel,
  maxLabel,
  ariaLabel,
  disabled,
  onChange,
}: Props) {
  const safe = Number.isFinite(value) ? Math.min(max, Math.max(min, value)) : min;
  const pct = max > min ? ((safe - min) / (max - min)) * 100 : 0;
  const text = displayValue ?? (Number.isInteger(step) ? String(Math.round(safe)) : safe.toFixed(2));

  return (
    <div className={`slider-field${disabled ? ' is-disabled' : ''}`}>
      {(label || displayValue !== '') && (
        <div className="slider-head">
          {label && <span className="slider-label">{label}</span>}
          <output className="slider-badge">{text}</output>
        </div>
      )}
      <input
        type="range"
        className="slider-input"
        aria-label={ariaLabel ?? label}
        disabled={disabled}
        min={min}
        max={max}
        step={step}
        value={safe}
        style={{
          background: `linear-gradient(to right, var(--accent) 0%, var(--accent) ${pct}%, var(--line) ${pct}%, var(--line) 100%)`,
        }}
        onChange={(event) => onChange(Number(event.target.value))}
      />
      {(minLabel || maxLabel) && (
        <div className="slider-ticks">
          <span>{minLabel ?? ''}</span>
          <span>{maxLabel ?? ''}</span>
        </div>
      )}
    </div>
  );
}
