import { useEffect, useState } from 'react';
import { useEscapeKey } from '../lib/backStack';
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
 * 等宽数字不跳动，支持聚焦期自由清空/键入多位数（失焦或回车提交钳制），以及 Escape 撤销。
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
  const [draft, setDraft] = useState<string | null>(null);

  useEffect(() => {
    if (disabled) setDraft(null);
  }, [disabled]);

  // 编辑草稿期间压入 Esc 栈顶，先撤销输入而不误关外层模态面板。
  useEscapeKey(!disabled && draft !== null, () => setDraft(null));

  const clamp = (next: number) => {
    const rounded = Number.isInteger(step) ? Math.round(next) : Math.round(next * 100) / 100;
    return Math.min(max, Math.max(min, rounded));
  };

  const commitDraft = (rawText: string) => {
    const trimmed = rawText.trim();
    if (trimmed !== '' && trimmed !== '-') {
      const parsed = Number(trimmed);
      if (Number.isFinite(parsed)) onChange(clamp(parsed));
    }
    setDraft(null);
  };

  const activeBase = () => {
    if (draft === null) return safe;
    const trimmed = draft.trim();
    if (trimmed === '' || trimmed === '-') return safe;
    const parsed = Number(trimmed);
    return Number.isFinite(parsed) ? parsed : safe;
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
        onClick={() => { setDraft(null); onChange(clamp(safe - step)); }}
      >
        <Minus size={14} />
      </button>
      <div className="stepper-value-wrap">
        <input
          type="text"
          inputMode={Number.isInteger(step) ? 'numeric' : 'decimal'}
          className="stepper-input"
          aria-label={ariaLabel}
          disabled={disabled}
          value={disabled || draft === null ? String(safe) : draft}
          onFocus={() => setDraft(String(safe))}
          onBlur={() => { if (draft !== null) commitDraft(draft); }}
          onChange={(event) => {
            setDraft(event.target.value);
          }}
          onKeyDown={(event) => {
            if (event.key === 'Enter') {
              event.preventDefault();
              commitDraft(draft ?? String(safe));
            } else if (event.key === 'Escape' && draft !== null) {
              event.preventDefault();
              event.stopPropagation();
              setDraft(null);
            } else if (event.key === 'ArrowUp') {
              event.preventDefault();
              const base = activeBase();
              if (!disabled && base < max) {
                const next = clamp(base + step);
                onChange(next);
                if (draft !== null) setDraft(String(next));
              }
            } else if (event.key === 'ArrowDown') {
              event.preventDefault();
              const base = activeBase();
              if (!disabled && base > min) {
                const next = clamp(base - step);
                onChange(next);
                if (draft !== null) setDraft(String(next));
              }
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
        onClick={() => { setDraft(null); onChange(clamp(safe + step)); }}
      >
        <Plus size={14} />
      </button>
    </div>
  );
}
