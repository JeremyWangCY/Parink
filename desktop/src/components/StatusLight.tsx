import type { LightState } from '../lib/sheetLights';
import { lightLabel, shortLightLabel } from '../lib/sheetLights';

interface StatusLightProps {
  light: LightState;
  /** 省略时用完整状态文案；compact 用短文案；iconOnly 只显示灯点图标。 */
  label?: string;
  detail?: string;
  compact?: boolean;
  iconOnly?: boolean;
  onClick?: () => void;
  title?: string;
  className?: string;
}

/** 常驻（蓝） / 关键词触发（绿）的状态灯。 */
export function StatusLight({ light, label, detail, compact = false, iconOnly = false, onClick, title, className }: StatusLightProps) {
  const text = label ?? (compact ? shortLightLabel(light) : lightLabel(light));
  const classes = ['light-toggle', `light-${light}`, compact ? 'light-compact' : '', iconOnly ? 'light-icon-only' : '', className ?? '']
    .filter(Boolean)
    .join(' ');
  const content = (
    <>
      <span className="light-dot" aria-hidden="true" />
      {!iconOnly && <span className="light-text">{text}</span>}
      {!iconOnly && detail && <span className="light-detail">{detail}</span>}
    </>
  );
  if (!onClick) {
    return <span className={classes} title={title ?? text} aria-label={iconOnly ? text : undefined}>{content}</span>;
  }
  return (
    <button
      type="button"
      className={classes}
      onClick={onClick}
      title={title ?? `点击切换：${text}`}
      aria-label={title ?? `当前${text}，点击切换`}
    >
      {content}
    </button>
  );
}
