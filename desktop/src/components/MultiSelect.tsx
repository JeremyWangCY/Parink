import { useRef, type KeyboardEvent, type ReactNode } from 'react';
import { Check } from './icons';
import { edgeSelectableIndex, nextSelectableIndex } from './Select';

export interface MultiSelectOption {
  value: string;
  label: string;
  description?: string;
  meta?: string;
  badge?: string;
  disabled?: boolean;
  action?: ReactNode;
  footer?: ReactNode;
}

interface Props {
  values: string[];
  options: MultiSelectOption[];
  onChange: (nextValues: string[], changedValue: string, selected: boolean) => void;
  ariaLabel?: string;
  labelledBy?: string;
  emptyText?: string;
  variant?: 'default' | 'compact' | 'card';
  className?: string;
  id?: string;
}

/** 统一应用内多选列表：用于多选分组勾选，支持方向键/Home/End/Enter/Space 与禁用项。 */
export function MultiSelect({
  values,
  options,
  onChange,
  ariaLabel,
  labelledBy,
  emptyText = '暂无可选项',
  variant = 'default',
  className,
  id,
}: Props) {
  const optionRefs = useRef<Array<HTMLButtonElement | null>>([]);

  const toggleOption = (opt: MultiSelectOption) => {
    if (opt.disabled) return;
    const currentlySelected = values.includes(opt.value);
    const nextSelected = !currentlySelected;
    const nextValues = nextSelected
      ? [...new Set([...values, opt.value])]
      : values.filter((item) => item !== opt.value);
    onChange(nextValues, opt.value, nextSelected);
  };

  const focusOption = (index: number) => {
    if (index >= 0) optionRefs.current[index]?.focus();
  };

  const onOptionKeyDown = (event: KeyboardEvent<HTMLButtonElement>, index: number, opt: MultiSelectOption) => {
    if (event.key === 'ArrowDown') {
      event.preventDefault();
      focusOption(nextSelectableIndex(options, index, 1));
    } else if (event.key === 'ArrowUp') {
      event.preventDefault();
      focusOption(nextSelectableIndex(options, index, -1));
    } else if (event.key === 'Home') {
      event.preventDefault();
      focusOption(edgeSelectableIndex(options, 'start'));
    } else if (event.key === 'End') {
      event.preventDefault();
      focusOption(edgeSelectableIndex(options, 'end'));
    } else if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      event.stopPropagation();
      toggleOption(opt);
    }
  };

  if (options.length === 0) {
    return (
      <div
        id={id}
        role="listbox"
        aria-multiselectable="true"
        aria-label={ariaLabel}
        aria-labelledby={labelledBy}
        className={`gorp-multiselect gorp-multiselect-${variant} ${className ?? ''}`.trim()}
      >
        <div className="gorp-multiselect-empty">{emptyText}</div>
      </div>
    );
  }

  return (
    <div
      id={id}
      role="listbox"
      aria-multiselectable="true"
      aria-label={ariaLabel}
      aria-labelledby={labelledBy}
      className={`gorp-multiselect gorp-multiselect-${variant} ${className ?? ''}`.trim()}
    >
      {options.map((opt, index) => {
        const selected = values.includes(opt.value);
        return (
          <div
            key={opt.value}
            className={`gorp-multiselect-item ${selected ? 'selected' : ''} ${opt.disabled ? 'disabled' : ''}`.trim()}
          >
            <div className="gorp-multiselect-row">
              <button
                ref={(el) => { optionRefs.current[index] = el; }}
                type="button"
                role="option"
                aria-selected={selected}
                aria-disabled={opt.disabled ? true : undefined}
                disabled={opt.disabled}
                className="gorp-multiselect-option"
                onClick={() => toggleOption(opt)}
                onKeyDown={(event) => onOptionKeyDown(event, index, opt)}
              >
                <span className={`gorp-multiselect-box ${selected ? 'checked' : ''}`} aria-hidden="true">
                  {selected && <Check size={12} />}
                </span>
                <span className="gorp-multiselect-copy">
                  <span className="gorp-multiselect-title">
                    <strong>{opt.label}</strong>
                    {opt.meta && <em className="gorp-multiselect-meta">{opt.meta}</em>}
                  </span>
                  {opt.description && <small>{opt.description}</small>}
                </span>
                {opt.badge && <span className="gorp-multiselect-badge">{opt.badge}</span>}
              </button>
              {opt.action && <div className="gorp-multiselect-action">{opt.action}</div>}
            </div>
            {opt.footer && <div className="gorp-multiselect-footer">{opt.footer}</div>}
          </div>
        );
      })}
    </div>
  );
}
