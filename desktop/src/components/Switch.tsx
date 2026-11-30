interface Props {
  checked: boolean;
  onChange: (checked: boolean) => void;
  disabled?: boolean;
  label?: string;
  labelledBy?: string;
  title?: string;
  className?: string;
  id?: string;
}

/** 统一布尔开关：用于启用/关闭类设置项，不用于多选勾选列表。 */
export function Switch({
  checked,
  onChange,
  disabled = false,
  label,
  labelledBy,
  title,
  className,
  id,
}: Props) {
  return (
    <button
      id={id}
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      aria-labelledby={labelledBy}
      disabled={disabled}
      title={title}
      className={`parink-switch ${checked ? 'checked' : ''} ${className ?? ''}`.trim()}
      onClick={() => {
        if (!disabled) onChange(!checked);
      }}
    >
      <span className="parink-switch-track" aria-hidden="true">
        <span className="parink-switch-thumb" />
      </span>
    </button>
  );
}
