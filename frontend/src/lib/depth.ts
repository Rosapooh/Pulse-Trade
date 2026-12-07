import type { PriceLevel } from '../api/types';

export interface DepthLevel {
  side: 'bid' | 'ask';
  price: number;
  /** Cumulative size from the best price out to this level. */
  total: number;
  x: number;
  y: number;
}

export interface DepthGeometry {
  bidArea: string;
  askArea: string;
  levels: DepthLevel[];
  /** x of the mid price between best bid and best ask, if both exist. */
  midX: number | null;
  maxTotal: number;
  xTicks: { x: number; price: number }[];
}

/**
 * The classic depth "mountain": cumulative bid size stepping up to the left of the spread and
 * cumulative ask size stepping up to the right. Numbers are for drawing only.
 *
 * @param bids best (highest) first, as the order book gives them
 * @param asks best (lowest) first
 */
export function depthGeometry(bids: PriceLevel[], asks: PriceLevel[], width: number, height: number,
                              padding = { top: 12, right: 12, bottom: 24, left: 12 }): DepthGeometry | null {
  if ((bids.length === 0 && asks.length === 0) || width <= 0 || height <= 0) {
    return null;
  }
  const cumulative = (levels: PriceLevel[]) => {
    let total = 0;
    return levels.map((l) => ({ price: Number(l.price), total: (total += Number(l.quantity)) }));
  };
  const bidPts = cumulative(bids);   // best → worst (prices falling)
  const askPts = cumulative(asks);   // best → worst (prices rising)
  const prices = [...bidPts, ...askPts].map((p) => p.price);
  let min = Math.min(...prices);
  let max = Math.max(...prices);
  if (min === max) {
    min -= 1;
    max += 1;
  }
  const maxTotal = Math.max(...bidPts.map((p) => p.total), ...askPts.map((p) => p.total));
  const plotW = width - padding.left - padding.right;
  const plotH = height - padding.top - padding.bottom;
  const base = padding.top + plotH;
  const x = (price: number) => padding.left + ((price - min) / (max - min)) * plotW;
  const y = (total: number) => padding.top + (1 - total / (maxTotal * 1.1)) * plotH;
  const f = (n: number) => n.toFixed(1);

  // Bids: walking left from the best bid, depth steps up at each level.
  let bidArea = '';
  if (bidPts.length) {
    const asc = [...bidPts].reverse(); // worst (lowest price, biggest total) → best
    bidArea = `M${f(x(asc[0].price))},${f(base)} V${f(y(asc[0].total))}`;
    for (let i = 1; i < asc.length; i++) {
      bidArea += ` H${f(x(asc[i].price))} V${f(y(asc[i].total))}`;
    }
    bidArea += ` V${f(base)} Z`;
  }
  // Asks: walking right from the best ask, depth steps up at each level.
  let askArea = '';
  if (askPts.length) {
    askArea = `M${f(x(askPts[0].price))},${f(base)} V${f(y(askPts[0].total))}`;
    for (let i = 1; i < askPts.length; i++) {
      askArea += ` H${f(x(askPts[i].price))} V${f(y(askPts[i].total))}`;
    }
    askArea += ` H${f(x(max))} V${f(base)} Z`;
  }

  const levels: DepthLevel[] = [
    ...bidPts.map((p) => ({ side: 'bid' as const, ...p, x: x(p.price), y: y(p.total) })),
    ...askPts.map((p) => ({ side: 'ask' as const, ...p, x: x(p.price), y: y(p.total) })),
  ];
  const midX = bidPts.length && askPts.length ? x((bidPts[0].price + askPts[0].price) / 2) : null;
  const xTicks = [0, 0.25, 0.5, 0.75, 1].map((t) => ({ x: padding.left + t * plotW, price: min + t * (max - min) }));
  return { bidArea, askArea, levels, midX, maxTotal, xTicks };
}
