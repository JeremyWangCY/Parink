import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useEscapeKey } from '../lib/backStack';
import { Check, ChevronDown } from './icons';

export interface SelectOption {
  value: string;
  label: string;
  description?: string;
  disabled?: boolean;
}

interface Props {
  value: string;
  options: SelectOption[];
  onChange: (value: string) => void;
  placeholder?: string;
  disabled?: boolean;
  ariaLabel?: string;
  className?: string;
  id?: string;
}

export function initialActiveIndex(options: SelectOption[], value: string): number {
  const selected = options.findIndex((item) => item.value === value && !item.disabled);
  if (selected >= 0) return selected;
  return options.findIndex((item) => !item.disabled);
}

export function nextSelectableIndex(options: readonly { disabled?: boolean }[], current: number, direction: 1 | -1): number {
  if (options.length === 0) return -1;
  const start = current >= 0 && current < options.length ? current : (direction === 1 ? -1 : 0);
  for (let step = 1; step <= options.length; step++) {
    const idx = (start + direction * step + options.length) % options.length;
    if (!options[idx].disabled) return idx;
  }
  return -1;
}

export function edgeSelectableIndex(options: readonly { disabled?: boolean }[], edge: 'start' | 'end'): number {
  if (edge === 'start') return options.findIndex((item) => !item.disabled);
  for (let i = options.length - 1; i >= 0; i--) {
    if (!options[i].disabled) return i;
  }
  return -1;
}

interface PopoverStyle {
  top?: number;
  bottom?: number;
  left: number;
  minWidth: number;
  maxWidth: number;
  maxHeight: number;
}

/** 统一应用内下拉选择器：替代原生 select，带键盘导航与浮层定位。 */
export function Select({
  value,
  options,
  onChange,
  placeholder = '请选择',
  disabled = false,
  ariaLabel,
  className,
  id,
}: Props) {
  const [open, setOpen] = useState(false);
  const [activeIndex, setActiveIndex] = useState(() => initialActiveIndex(options, value));
  const [popoverStyle, setPopoverStyle] = useState<PopoverStyle | null>(null);
  const rootRef = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const popoverRef = useRef<HTMLDivElement>(null);
  const listboxId = useId();
  const baseOptionId = useId();

  const selectedOption = options.find((item) => item.value === value) ?? null;

  const updatePosition = useCallback(() => {
    const trigger = triggerRef.current;
    if (!trigger || typeof window === 'undefined') return;
    const rect = trigger.getBoundingClientRect();
    const vw = window.innerWidth || 1280;
    const vh = window.innerHeight || 800;
    const minWidth = Math.max(rect.width, 152);
    const maxWidth = Math.min(Math.max(rect.width, 320), vw - 16);
    const spaceBelow = vh - rect.bottom - 8;
    const spaceAbove = rect.top - 8;
    const estimatedHeight = Math.min(Math.max(options.length, 1) * 34 + 12, 260);
    const placeTop = spaceBelow < estimatedHeight && spaceAbove > spaceBelow;
    const left = Math.max(8, Math.min(rect.left, vw - minWidth - 8));

    setPopoverStyle({
      top: placeTop ? undefined : rect.bottom + 4,
      bottom: placeTop ? vh - rect.top + 4 : undefined,
      left,
      minWidth,
      maxWidth,
      maxHeight: Math.max(120, Math.min(260, placeTop ? spaceAbove : spaceBelow)),
    });
  }, [options.length]);

  const openMenu = useCallback((nextIndex?: number) => {
    if (disabled) return;
    setActiveIndex(nextIndex ?? initialActiveIndex(options, value));
    setOpen(true);
  }, [disabled, options, value]);

  const closeMenu = useCallback((restoreFocus: boolean) => {
    setOpen(false);
    if (restoreFocus) {
      triggerRef.current?.focus();
    }
  }, []);

  // 注册在 Esc 栈顶，避免所在模态面板（SettingsCenter / StageDrawer 等）先一步吞掉 Esc 关闭整页。
  useEscapeKey(open, () => closeMenu(true));

  const selectAt = useCallback((index: number) => {
    const opt = options[index];
    if (!opt || opt.disabled) return;
    onChange(opt.value);
    closeMenu(true);
  }, [closeMenu, onChange, options]);

  useLayoutEffect(() => {
    if (!open) return;
    updatePosition();
    popoverRef.current?.focus();
  }, [open, updatePosition]);

  useEffect(() => {
    if (!open) return;
    const onPointer = (event: MouseEvent) => {
      const target = event.target as Node | null;
      if (rootRef.current?.contains(target) || popoverRef.current?.contains(target)) return;
      setOpen(false);
    };
    const onScrollOrResize = () => updatePosition();
    document.addEventListener('mousedown', onPointer);
    window.addEventListener('resize', onScrollOrResize);
    window.addEventListener('scroll', onScrollOrResize, true);
    return () => {
      document.removeEventListener('mousedown', onPointer);
      window.removeEventListener('resize', onScrollOrResize);
      window.removeEventListener('scroll', onScrollOrResize, true);
    };
  }, [open, updatePosition]);

  useEffect(() => {
    if (!open || activeIndex < 0) return;
    const el = popoverRef.current?.querySelector<HTMLElement>(`#${CSS.escape(`${baseOptionId}-${activeIndex}`)}`);
    el?.scrollIntoView?.({ block: 'nearest' });
  }, [open, activeIndex, baseOptionId]);

  const onTriggerKeyDown = (event: React.KeyboardEvent<HTMLButtonElement>) => {
    if (disabled) return;
    if (event.key === 'ArrowDown') {
      event.preventDefault();
      if (!open) openMenu(initialActiveIndex(options, value));
      else setActiveIndex((current) => nextSelectableIndex(options, current, 1));
    } else if (event.key === 'ArrowUp') {
      event.preventDefault();
      if (!open) openMenu(initialActiveIndex(options, value));
      else setActiveIndex((current) => nextSelectableIndex(options, current, -1));
    } else if (event.key === 'Escape' && open) {
      event.preventDefault();
      event.stopPropagation();
      closeMenu(true);
    }
  };

  const onListKeyDown = (event: React.KeyboardEvent<HTMLDivElement>) => {
    if (event.key === 'ArrowDown') {
      event.preventDefault();
      setActiveIndex((current) => nextSelectableIndex(options, current, 1));
    } else if (event.key === 'ArrowUp') {
      event.preventDefault();
      setActiveIndex((current) => nextSelectableIndex(options, current, -1));
    } else if (event.key === 'Home') {
      event.preventDefault();
      setActiveIndex(edgeSelectableIndex(options, 'start'));
    } else if (event.key === 'End') {
      event.preventDefault();
      setActiveIndex(edgeSelectableIndex(options, 'end'));
    } else if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      event.stopPropagation();
      if (activeIndex >= 0) selectAt(activeIndex);
      else closeMenu(true);
    } else if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      closeMenu(true);
    } else if (event.key === 'Tab') {
      setOpen(false);
    }
  };

  const popoverNode = open ? (
    <div
      ref={popoverRef}
      id={listboxId}
      role="listbox"
      aria-label={ariaLabel}
      aria-activedescendant={activeIndex >= 0 ? `${baseOptionId}-${activeIndex}` : undefined}
      tabIndex={-1}
      className="parink-select-popover"
      style={popoverStyle ? {
        top: popoverStyle.top !== undefined ? `${popoverStyle.top}px` : undefined,
        bottom: popoverStyle.bottom !== undefined ? `${popoverStyle.bottom}px` : undefined,
        left: `${popoverStyle.left}px`,
        minWidth: `${popoverStyle.minWidth}px`,
        maxWidth: `${popoverStyle.maxWidth}px`,
        maxHeight: `${popoverStyle.maxHeight}px`,
      } : undefined}
      onMouseDown={(event) => event.stopPropagation()}
      onClick={(event) => {
        if (event.target === event.currentTarget) event.preventDefault();
        event.stopPropagation();
      }}
      onKeyDown={onListKeyDown}
    >
      {options.length === 0 ? (
        <div className="parink-select-empty">暂无可选项</div>
      ) : (
        options.map((opt, index) => {
          const isSelected = opt.value === value;
          const isActive = index === activeIndex;
          return (
            <button
              key={`${opt.value}-${index}`}
              id={`${baseOptionId}-${index}`}
              type="button"
              role="option"
              aria-selected={isSelected}
              disabled={opt.disabled}
              className={`parink-select-option ${isSelected ? 'selected' : ''} ${isActive ? 'active' : ''}`}
              onMouseEnter={() => {
                if (!opt.disabled) setActiveIndex(index);
              }}
              onClick={(event) => {
                event.stopPropagation();
                selectAt(index);
              }}
            >
              <span className="parink-select-option-text">
                <strong>{opt.label}</strong>
                {opt.description && <small>{opt.description}</small>}
              </span>
              {isSelected && <Check size={14} className="parink-select-check" aria-hidden="true" />}
            </button>
          );
        })
      )}
    </div>
  ) : null;

  return (
    <div ref={rootRef} className={`parink-select ${open ? 'open' : ''} ${className ?? ''}`.trim()}>
      <button
        ref={triggerRef}
        id={id}
        type="button"
        role="combobox"
        aria-haspopup="listbox"
        aria-expanded={open}
        aria-controls={open ? listboxId : undefined}
        aria-label={ariaLabel}
        disabled={disabled}
        className="parink-select-trigger"
        onClick={() => {
          if (open) closeMenu(false);
          else openMenu();
        }}
        onKeyDown={onTriggerKeyDown}
      >
        <span className={`parink-select-value ${selectedOption ? '' : 'placeholder'}`}>
          {selectedOption ? selectedOption.label : placeholder}
        </span>
        <ChevronDown size={14} className="parink-select-chevron" aria-hidden="true" />
      </button>
      {popoverNode && (typeof document !== 'undefined' && document.body
        ? createPortal(popoverNode, document.body)
        : popoverNode)}
    </div>
  );
}
