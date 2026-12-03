import { BookOpen, Wand2 } from './icons';
import { uia } from '../lib/uia';
import type { CardSummary } from '../types';

interface Props {
  zone: 'bench' | 'books';
  cards?: CardSummary[];
  onOpenWorkbench?: (card: CardSummary) => void;
  onOpenWorldbooks?: () => void;
}

/**
 * 分区入口页：侧栏切到「工作台 / 世界书」时，主区必须跟着换。
 * 以前主区固定在对话页，选中态和画布内容互相矛盾（走查 P1-1）。
 */
export function ZoneHome({ zone, cards = [], onOpenWorkbench, onOpenWorldbooks }: Props) {
  if (zone === 'books') {
    return (
      <main className="zone-home" {...uia('zone.books', '世界书分区')}>
        <BookOpen size={20} />
        <h1>世界书</h1>
        <button type="button" className="primary" onClick={() => onOpenWorldbooks?.()}>打开世界书库</button>
      </main>
    );
  }

  return (
    <main className="zone-home" {...uia('zone.bench', '工作台分区')}>
      <Wand2 size={20} />
      <h1>工作台</h1>
      {cards.length === 0 ? (
        <p className="muted">暂无角色卡</p>
      ) : (
        <div className="zone-home-list">
          {cards.map((card) => (
            <button key={card.id} type="button" className="zone-home-card" onClick={() => onOpenWorkbench?.(card)}>
              <strong>{card.name}</strong>
              {card.creator && <small>{card.creator}</small>}
            </button>
          ))}
        </div>
      )}
    </main>
  );
}
