import { describe, expect, it } from 'vitest';
import { book } from '../test/fakes';
import { emptyBook, onDelta, onSnapshot, resetSync, topAsks, topBids } from './orderBook';

const BTC = 'BTC-USD';
const prices = (levels: { price: string }[]) => levels.map((l) => l.price);

describe('order book sync', () => {
  it('installs a snapshot sorted best-first on each side', () => {
    const state = onSnapshot(emptyBook(BTC),
      book(BTC, 5, [['99', '1'], ['100', '2'], ['98.5', '3']], [['102', '1'], ['101', '4']]));

    expect(state.synced).toBe(true);
    expect(state.sequence).toBe(5);
    expect(prices(topBids(state, 10))).toEqual(['100', '99', '98.5']);
    expect(prices(topAsks(state, 10))).toEqual(['101', '102']);
    expect(prices(topBids(state, 2))).toEqual(['100', '99']);
  });

  it('buffers deltas until the snapshot, then applies only the newer ones', () => {
    let state = emptyBook(BTC);
    state = onDelta(state, book(BTC, 4, [['100', '9']]));  // older than snapshot → dropped
    state = onDelta(state, book(BTC, 7, [['100', '5']]));  // newer → applied
    expect(state.synced).toBe(false);
    expect(state.bids.size).toBe(0);

    state = onSnapshot(state, book(BTC, 6, [['100', '2']]));

    expect(topBids(state, 1)[0].quantity).toBe('5');
    expect(state.sequence).toBe(7);
    expect(state.buffer).toEqual([]);
  });

  it('applies live deltas as absolute level quantities and removes zero levels', () => {
    let state = onSnapshot(emptyBook(BTC), book(BTC, 1, [['100', '2'], ['99', '1']], [['101', '3']]));

    state = onDelta(state, book(BTC, 2, [['100', '0'], ['98', '4']], [['101', '1.5']]));

    expect(prices(topBids(state, 10))).toEqual(['99', '98']);
    expect(topAsks(state, 1)[0].quantity).toBe('1.5');
  });

  it('ignores stale or duplicate deltas', () => {
    let state = onSnapshot(emptyBook(BTC), book(BTC, 10, [['100', '2']]));
    state = onDelta(state, book(BTC, 10, [['100', '7']]));
    state = onDelta(state, book(BTC, 3, [['100', '8']]));

    expect(topBids(state, 1)[0].quantity).toBe('2');
  });

  it('accepts sequence jumps (commands without book changes publish nothing)', () => {
    let state = onSnapshot(emptyBook(BTC), book(BTC, 10));
    state = onDelta(state, book(BTC, 25, [['100', '1']]));

    expect(state.sequence).toBe(25);
    expect(state.bids.size).toBe(1);
  });

  it('treats differently formatted equal prices as the same level', () => {
    let state = onSnapshot(emptyBook(BTC), book(BTC, 1, [['50000.10', '1']]));
    state = onDelta(state, book(BTC, 2, [['50000.1', '0']]));

    expect(state.bids.size).toBe(0);
  });

  it('ignores messages for another symbol', () => {
    const state = emptyBook(BTC);
    expect(onDelta(state, book('ETH-USD', 1, [['1', '1']]))).toBe(state);
    expect(onSnapshot(state, book('ETH-USD', 1))).toBe(state);
  });

  it('resync drops the snapshot so the next one is authoritative', () => {
    let state = onSnapshot(emptyBook(BTC), book(BTC, 5, [['100', '1']]));
    state = resetSync(state);
    state = onDelta(state, book(BTC, 9, [['101', '1']]));     // buffered while resyncing
    state = onSnapshot(state, book(BTC, 8, [['99', '1']]));   // replaces old levels

    expect(prices(topBids(state, 10))).toEqual(['101', '99']);
  });

  it('never mutates the previous state', () => {
    const before = onSnapshot(emptyBook(BTC), book(BTC, 1, [['100', '1']]));
    onDelta(before, book(BTC, 2, [['100', '0']]));

    expect(before.bids.size).toBe(1);
  });
});
