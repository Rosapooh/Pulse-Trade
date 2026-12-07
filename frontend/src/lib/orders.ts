import type { Order, Trade } from '../api/types';
import { compareDecimal, subtract as subtractDecimal } from './decimal';

/**
 * Inserts or replaces an order, newest order first. REST responses and WebSocket updates can
 * arrive in either order, so a stale version never replaces a newer one: newer updatedAt wins,
 * and on a tie the one with more filled quantity wins (fills only ever increase).
 */
export function upsertOrder(orders: Order[], incoming: Order): Order[] {
  const index = orders.findIndex((o) => o.orderId === incoming.orderId);
  if (index === -1) {
    return [incoming, ...orders].sort((a, b) => b.orderId - a.orderId);
  }
  if (!isNewer(incoming, orders[index])) {
    return orders;
  }
  const next = orders.slice();
  next[index] = incoming;
  return next;
}

export function upsertOrders(orders: Order[], incoming: Order[]): Order[] {
  return incoming.reduce(upsertOrder, orders);
}

function isNewer(candidate: Order, existing: Order): boolean {
  const byTime = Date.parse(candidate.updatedAt) - Date.parse(existing.updatedAt);
  if (byTime !== 0) {
    return byTime > 0;
  }
  if (candidate.status !== existing.status && isTerminal(candidate) && !isTerminal(existing)) {
    return true;
  }
  return compareDecimal(candidate.filledQuantity, existing.filledQuantity) >= 0;
}

function isTerminal(o: Order): boolean {
  return o.status === 'FILLED' || o.status === 'CANCELLED' || o.status === 'REJECTED';
}

/** Merges trades by tradeId (unique per symbol), newest first, keeping at most `limit`. */
export function mergeTrades(current: Trade[], incoming: Trade[], limit: number): Trade[] {
  const byId = new Map<number, Trade>();
  for (const t of [...current, ...incoming]) {
    byId.set(t.tradeId, t);
  }
  return [...byId.values()].sort((a, b) => b.tradeId - a.tradeId).slice(0, limit);
}

export interface FillEvent {
  order: Order;
  /** Quantity filled since the previous snapshot. */
  filled: string;
}

/**
 * Orders whose filled quantity grew since `previous` (orderId → filledQuantity). Orders seen for
 * the first time are not reported: their fills were already shown when they were placed or loaded.
 */
export function newFills(previous: Map<number, string>, orders: Order[]): FillEvent[] {
  const events: FillEvent[] = [];
  for (const o of orders) {
    const before = previous.get(o.orderId);
    if (before !== undefined && compareDecimal(o.filledQuantity, before) > 0) {
      events.push({ order: o, filled: subtractDecimal(o.filledQuantity, before) });
    }
  }
  return events;
}
