import { BookOpen, Wand2 } from './icons';
import { uia } from '../lib/uia';
import type { CardSummary } from '../types';

interface Props {
  zone: 'bench' | 'books';
  cards?: CardSummary[];
}

/**
 * 分区入口页：侧栏切到「工作台 / 世界书」时，主区必须跟着换。
 * 以前主区固定在对话页，选中态和画布内容互相矛盾（走查 P1-1）。
 * 主区不再放主色实心按钮：列表已在左栏，重复入口只保留文字级提示。
 */
export function ZoneHome({ zone, cards = [] }: Props) {
  if (zone === 'books') {
    return (
      <main className="zone-home" {...uia('zone.books', '世界书分区')}>
        <BookOpen size={20} />
        <h1>世界书</h1>
        <p className="muted">从左侧选择一本世界书，或新建一本</p>
      </main>
    );
  }

  if (!cards.length) {
    return (
      <main className="zone-home" {...uia('zone.bench', '工作台分区')}>
        <Wand2 size={20} />
        <h1>工作台</h1>
        <p className="muted">暂无角色卡</p>
      </main>
    );
  }

  return (
    <main className="zone-home" {...uia('zone.bench', '工作台分区')}>
      <Wand2 size={20} />
      <h1>工作台</h1>
      <p className="muted">从左侧选一张角色卡</p>
      <ol className="zone-home-steps">
        <li>选卡后进入改造步骤</li>
        <li>调世界书与正则脚本</li>
        <li>存回角色卡并开新对话</li>
      </ol>
    </main>
  );
}
