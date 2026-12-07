import type { Trade } from '../api/types';

export interface ChartPoint {
  x: number;
  y: number;
  trade: Trade;
}

export interface ChartGeometry {
  points: ChartPoint[];
  /** SVG path through the points. */
  line: string;
  /** Closed path down to the baseline, for the gradient fill. */
  area: string;
  /** Horizontal grid lines with their price labels. */
  yTicks: { y: number; price: number }[];
  lastY: number;
  min: number;
  max: number;
}

/**
 * Lays out a "tick chart" of trades: evenly spaced in trade order (oldest left), price on the
 * y axis with 10% headroom. Numbers are fine here: this is only for drawing.
 *
 * @param newestFirst trades as the API returns them
 */
export function chartGeometry(newestFirst: Trade[], width: number, height: number,
                              padding = { top: 12, right: 64, bottom: 12, left: 8 }): ChartGeometry | null {
  if (newestFirst.length === 0 || width <= 0 || height <= 0) {
    return null;
  }
  const trades = [...newestFirst].reverse();
  const prices = trades.map((t) => Number(t.price));
  let min = Math.min(...prices);
  let max = Math.max(...prices);
  if (min === max) {
    // flat line: give it some room so it sits in the middle
    const pad = Math.max(Math.abs(min) * 0.001, 1);
    min -= pad;
    max += pad;
  } else {
    const pad = (max - min) * 0.1;
    min -= pad;
    max += pad;
  }

  const plotW = width - padding.left - padding.right;
  const plotH = height - padding.top - padding.bottom;
  const x = (i: number) => padding.left + (trades.length === 1 ? plotW / 2 : (i / (trades.length - 1)) * plotW);
  const y = (price: number) => padding.top + (1 - (price - min) / (max - min)) * plotH;

  const points = trades.map((trade, i) => ({ x: x(i), y: y(prices[i]), trade }));
  const line = points.map((p, i) => `${i === 0 ? 'M' : 'L'}${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(' ');
  const baseline = (padding.top + plotH).toFixed(1);
  const area = `${line} L${points[points.length - 1].x.toFixed(1)},${baseline} L${points[0].x.toFixed(1)},${baseline} Z`;

  const yTicks = [0, 1, 2, 3, 4].map((i) => {
    const price = min + ((max - min) * (4 - i)) / 4;
    return { y: y(price), price };
  });

  return { points, line, area, yTicks, lastY: points[points.length - 1].y, min, max };
}

/** Index of the point closest to a horizontal mouse position. */
export function nearestPoint(points: ChartPoint[], mouseX: number): number {
  let best = 0;
  for (let i = 1; i < points.length; i++) {
    if (Math.abs(points[i].x - mouseX) < Math.abs(points[best].x - mouseX)) {
      best = i;
    }
  }
  return best;
}
