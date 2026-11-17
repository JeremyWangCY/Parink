import { getCurrentWindow } from '@tauri-apps/api/window';

type Direction = 'North' | 'South' | 'East' | 'West' | 'NorthEast' | 'NorthWest' | 'SouthEast' | 'SouthWest';

const grips: Array<{ direction: Direction; className: string }> = [
  { direction: 'North', className: 'n' },
  { direction: 'South', className: 's' },
  { direction: 'East', className: 'e' },
  { direction: 'West', className: 'w' },
  { direction: 'NorthEast', className: 'ne' },
  { direction: 'NorthWest', className: 'nw' },
  { direction: 'SouthEast', className: 'se' },
  { direction: 'SouthWest', className: 'sw' },
];

export function WindowGrips() {
  const start = (direction: Direction) => {
    void getCurrentWindow().startResizeDragging(direction).catch(() => undefined);
  };
  return <div className="window-grips" aria-hidden>
    {grips.map((grip) => <span key={grip.direction} className={`window-grip ${grip.className}`} onMouseDown={(event) => { event.preventDefault(); start(grip.direction); }} />)}
  </div>;
}
