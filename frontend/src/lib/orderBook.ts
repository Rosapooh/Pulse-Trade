import type { OrderBookMessage, PriceLevel } from '../api/types';
import { compareDecimal, isZero } from './decimal';

/**
 * Client-side L2 book kept in sync with the server:
 *
 *   1. Subscribe to deltas and start BUFFERING them.
 *   2. Fetch a REST snapshot (it carries the engine sequence it reflects).
 *   3. Apply buffered deltas with sequence > snapshot.sequence, drop older ones.
 *   4. From then on apply each delta as it arrives (again dropping stale ones).
 *
 * Every delta level carries the level's new absolute quantity ("0" = removed), so applying
 * one is a simple set/delete. Sequence numbers can skip (commands that don't change the book
 * publish nothing), so a jump is not a gap.
 */
export interface BookState {
  symbol: string;
  /** Sequence of the last snapshot/delta applied; -1 until the snapshot arrives. */
  sequence: number;
  synced: boolean;
  bids: Map<string, PriceLevel>;
  asks: Map<string, PriceLevel>;
  /** Deltas received before the snapshot. */
  buffer: OrderBookMessage[];
}

export function emptyBook(symbol: string): BookState {
  return { symbol, sequence: -1, synced: false, bids: new Map(), asks: new Map(), buffer: [] };
}

/** Handles a live delta: buffered until synced, otherwise applied unless stale. Never mutates. */
export function onDelta(state: BookState, delta: OrderBookMessage): BookState {
  if (delta.symbol !== state.symbol) {
    return state;
  }
  if (!state.synced) {
    return { ...state, buffer: [...state.buffer, delta] };
  }
  return apply(state, delta);
}

/** Installs a snapshot and replays any buffered deltas newer than it. */
export function onSnapshot(state: BookState, snapshot: OrderBookMessage): BookState {
  if (snapshot.symbol !== state.symbol) {
    return state;
  }
  let next: BookState = {
    symbol: state.symbol,
    sequence: snapshot.sequence,
    synced: true,
    bids: toMap(snapshot.bids),
    asks: toMap(snapshot.asks),
    buffer: [],
  };
  for (const delta of state.buffer) {
    next = apply(next, delta);
  }
  return next;
}

/** Drops the snapshot (e.g. after a reconnect) so the next snapshot resynchronises the book. */
export function resetSync(state: BookState): BookState {
  return { ...state, synced: false, buffer: [] };
}

function apply(state: BookState, delta: OrderBookMessage): BookState {
  if (delta.sequence <= state.sequence) {
    return state; // already included in the snapshot or an earlier delta
  }
  return {
    ...state,
    sequence: delta.sequence,
    bids: applyLevels(state.bids, delta.bids),
    asks: applyLevels(state.asks, delta.asks),
  };
}

function applyLevels(current: Map<string, PriceLevel>, changes: PriceLevel[]): Map<string, PriceLevel> {
  if (changes.length === 0) {
    return current;
  }
  const next = new Map(current);
  for (const level of changes) {
    const key = priceKey(level.price);
    if (isZero(level.quantity)) {
      next.delete(key);
    } else {
      next.set(key, level);
    }
  }
  return next;
}

function toMap(levels: PriceLevel[]): Map<string, PriceLevel> {
  return new Map(levels.map((l) => [priceKey(l.price), l]));
}

/** "50000.10" and "50000.1" must be the same level. */
function priceKey(price: string): string {
  return price.includes('.') ? price.replace(/\.?0+$/, '') : price;
}

/** Best bids first (highest price), limited to depth. */
export function topBids(state: BookState, depth: number): PriceLevel[] {
  return [...state.bids.values()].sort((a, b) => compareDecimal(b.price, a.price)).slice(0, depth);
}

/** Best asks first (lowest price), limited to depth. */
export function topAsks(state: BookState, depth: number): PriceLevel[] {
  return [...state.asks.values()].sort((a, b) => compareDecimal(a.price, b.price)).slice(0, depth);
}
