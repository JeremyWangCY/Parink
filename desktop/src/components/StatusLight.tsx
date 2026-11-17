import type { LightState } from '../lib/sheetLights';
import { lightLabel, shortLightLabel } from '../lib/sheetLights';

interface StatusLightProps {
  light: LightState;
  /** 省略时用完整状态文案；compact 用短文案。 */
  label?: string;
  detail?: string;
  compact?: boolean;
  onClick?: () => void;
  title?: string;
  className?: string;
}

/** 蓝灯常驻 / 绿灯触发的可点击状态灯；文字始终可见，不只靠颜色。 */
export function StatusLight({ light, label, detail, compact = false, onClick, title, className }: StatusLightProps) {
  const text = label ?? (compact ? shortLightLabel(light) : lightLabel(light));
  const classes = ['light-toggle', `light-${light}`, compact ? 'light-compact' : '', className ?? '']
    .filter(Boolean)
    .join(' ');
  const content = (
    <>
      <span className="light-dot" aria-hidden="true" />
      <span className="light-text">{text}</span>
      {detail && <span className="light-detail">{detail}</span>}
    </>
  );
  if (!onClick) {
    return <span className={classes} title={title ?? text}>{content}</span>;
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
