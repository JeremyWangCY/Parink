import type { ReactNode } from 'react';

export interface SegmentedOption {
  value: string;
  label: ReactNode;
}

interface Props {
  value: string;
  options: SegmentedOption[];
  onChange: (value: string) => void;
  ariaLabel?: string;
  disabled?: boolean;
  compact?: boolean;
}

/**
 * 分段切换条（对齐 Kotlin `SegmentedButton`）：用于 2–4 项互斥模式切换
 * （主题、规则体系、叙述人称、注入角色、图片后端归属等），比下拉更直观且触达更快。
 */
export function Segmented({ value, options, onChange, ariaLabel, disabled, compact }: Props) {
  return (
    <div
      className={`segmented-control${compact ? ' compact' : ''}${disabled ? ' is-disabled' : ''}`}
      role="radiogroup"
      aria-label={ariaLabel}
    >
      {options.map((option) => {
        const active = option.value === value;
        return (
          <button
            key={option.value}
            type="button"
            role="radio"
            aria-checked={active}
            disabled={disabled}
            className={`segmented-item${active ? ' active' : ''}`}
            onClick={() => onChange(option.value)}
          >
            {option.label}
          </button>
        );
      })}
    </div>
  );
}
