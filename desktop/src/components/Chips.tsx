interface ChipOption {
  value: string;
  label: string;
}

interface Props {
  value: string;
  options: ChipOption[];
  onChange: (value: string) => void;
  ariaLabel?: string;
  /** 允许再次点击已选项取消（对应 Kotlin 里「点第二次回到默认」的 chip，例如温度跟随默认）。 */
  allowClear?: boolean;
  clearValue?: string;
}

/**
 * 有限枚举用 chips 一行铺开（对齐 Kotlin `FilterChip` 的用法）。
 *
 * 选型约定：枚举值不超过 ~8 个、且一眼能扫完的，用 chips 而不是下拉；
 * 长列表（模型、服务、预设）才用 `Select`。
 */
export function Chips({ value, options, onChange, ariaLabel, allowClear, clearValue = '' }: Props) {
  return (
    <div className="choice-chips" role="radiogroup" aria-label={ariaLabel}>
      {options.map((option) => {
        const active = option.value === value;
        return (
          <button
            key={option.value}
            type="button"
            role="radio"
            aria-checked={active}
            className={`choice-chip${active ? ' active' : ''}`}
            onClick={() => onChange(allowClear && active ? clearValue : option.value)}
          >
            {option.label}
          </button>
        );
      })}
    </div>
  );
}