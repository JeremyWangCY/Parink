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
        <p>世界书是跨卡共用的设定资料。可以直接从左侧选一本打开，或进总览导入。</p>
        <button type="button" className="primary" onClick={() => onOpenWorldbooks?.()}>打开世界书库</button>
      </main>
    );
  }

  return (
    <main className="zone-home" {...uia('zone.bench', '工作台分区')}>
      <Wand2 size={20} />
      <h1>工作台</h1>
      <p>选一张角色卡开始初始化与验收。工作台会覆盖在对话之上，关掉后回到原来的位置。</p>
      {cards.length === 0 ? (
        <p className="muted">还没有角色卡，先在「角色卡」分区导入一张。</p>
      ) : (
        <div className="zone-home-list">
          {cards.map((card) => (
            <button key={card.id} type="button" className="zone-home-card" onClick={() => onOpenWorkbench?.(card)}>
              <strong>{card.name}</strong>
              <small>{card.creator || '未知作者'}</small>
            </button>
          ))}
        </div>
      )}
    </main>
  );
}
