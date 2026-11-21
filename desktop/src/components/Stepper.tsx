import { Minus, Plus } from './icons';

interface Props {
  value: number;
  min?: number;
  max?: number;
  step?: number;
  unit?: string;
  ariaLabel?: string;
  disabled?: boolean;
  onChange: (value: number) => void;
}

/**
 * 数字步进器（对齐 Kotlin `Kit.kt` `StepperRow`）：`− 数值[单位] +` 胶囊，
 * 等宽数字不跳动，同时支持直接键入数字、方向键微调与边界钳制。
 */
export function Stepper({
  value,
  min = Number.NEGATIVE_INFINITY,
  max = Number.POSITIVE_INFINITY,
  step = 1,
  unit,
  ariaLabel,
  disabled,
  onChange,
}: Props) {
  const safe = Number.isFinite(value) ? value : (Number.isFinite(min) ? min : 0);
  const clamp = (next: number) => {
    const rounded = Number.isInteger(step) ? Math.round(next) : Math.round(next * 100) / 100;
    return Math.min(max, Math.max(min, rounded));
  };
  const canMinus = !disabled && safe > min;
  const canPlus = !disabled && safe < max;

  return (
    <div className={`stepper-control${disabled ? ' is-disabled' : ''}`} role="group" aria-label={ariaLabel}>
      <button
        type="button"
        className="stepper-btn"
        disabled={!canMinus}
        aria-label={ariaLabel ? `减少${ariaLabel}` : '减少'}
        onClick={() => onChange(clamp(safe - step))}
      >
        <Minus size={14} />
      </button>
      <div className="stepper-value-wrap">
        <input
          type="text"
          inputMode="numeric"
          className="stepper-input"
          aria-label={ariaLabel}
          disabled={disabled}
          value={String(safe)}
          onChange={(event) => {
            const raw = event.target.value.trim();
            if (raw === '' || raw === '-') return;
            const parsed = Number(raw);
            if (Number.isFinite(parsed)) onChange(clamp(parsed));
          }}
          onKeyDown={(event) => {
            if (event.key === 'ArrowUp') {
              event.preventDefault();
              if (canPlus) onChange(clamp(safe + step));
            } else if (event.key === 'ArrowDown') {
              event.preventDefault();
              if (canMinus) onChange(clamp(safe - step));
            }
          }}
        />
        {unit && <span className="stepper-unit">{unit}</span>}
      </div>
      <button
        type="button"
        className="stepper-btn"
        disabled={!canPlus}
        aria-label={ariaLabel ? `增加${ariaLabel}` : '增加'}
        onClick={() => onChange(clamp(safe + step))}
      >
        <Plus size={14} />
      </button>
    </div>
  );
}
