import type { Trade } from '../api/types';
import { add, compareDecimal, subtract } from './decimal';

export interface MarketStats {
  last: string;
  /** Direction of the latest price move: last trade vs the one before it. */
  tick: 'up' | 'down' | 'flat';
  /** Change from the oldest to the newest trade in the window. */
  change: string;
  /** Percentage change, for display only (number precision is fine here). */
  changePercent: number;
  high: string;
  low: string;
  /** Total quantity traded in the window (base units). */
  volume: string;
  count: number;
}

/** Statistics over a window of trades given newest first (as the API returns them). Null if empty. */
export function marketStats(newestFirst: Trade[]): MarketStats | null {
  if (newestFirst.length === 0) {
    return null;
  }
  const last = newestFirst[0].price;
  const first = newestFirst[newestFirst.length - 1].price;
  let high = last;
  let low = last;
  let volume = '0';
  for (const t of newestFirst) {
    if (compareDecimal(t.price, high) > 0) high = t.price;
    if (compareDecimal(t.price, low) < 0) low = t.price;
    volume = add(volume, t.quantity);
  }
  const previous = newestFirst[1]?.price;
  const cmp = previous === undefined ? 0 : compareDecimal(last, previous);
  const change = subtract(last, first);
  return {
    last,
    tick: cmp > 0 ? 'up' : cmp < 0 ? 'down' : 'flat',
    change,
    changePercent: Number(first) === 0 ? 0 : (Number(change) / Number(first)) * 100,
    high,
    low,
    volume,
    count: newestFirst.length,
  };
}

/** "+1.25%" / "-0.40%" / "0.00%". */
export function formatPercent(value: number): string {
  const sign = value > 0 ? '+' : '';
  return `${sign}${value.toFixed(2)}%`;
}
