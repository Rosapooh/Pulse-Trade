// @vitest-environment node
/**
 * Contract test against a REAL running backend, using the production client code (ApiClient,
 * StompMarketStream, order book sync). Skipped unless OME_LIVE_URL is set:
 *
 *   OME_LIVE_URL=http://localhost:8080 npx vitest run src/test/live.contract.test.ts
 */
import { afterAll, describe, expect, it } from 'vitest';
import { ApiClient } from '../api/client';
import { StompMarketStream, topics, type MarketStream } from '../api/stream';
import type { Order, OrderBookMessage, Trade } from '../api/types';
import { compareDecimal, isMultipleOf, multiply } from '../lib/decimal';
import { emptyBook, onDelta, onSnapshot, topAsks, topBids, type BookState } from '../lib/orderBook';

const BASE = process.env.OME_LIVE_URL;
const SYMBOL = 'ETH-USD';

describe.skipIf(!BASE)('live backend contract', () => {
  const streams: MarketStream[] = [];
  afterAll(() => streams.forEach((s) => s.close()));

  function connect(token: string | null): Promise<StompMarketStream> {
    const url = BASE!.replace(/^http/, 'ws') + '/ws';
    const stream = new StompMarketStream({ url, token, reconnectDelayMs: 500 });
    streams.push(stream);
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('STOMP connect timeout')), 10_000);
      stream.onStatus((s) => {
        if (s === 'connected') {
          clearTimeout(timer);
          resolve(stream);
        }
      });
    });
  }

  async function until<T>(get: () => T | undefined, what: string): Promise<T> {
    const deadline = Date.now() + 10_000;
    for (;;) {
      const value = get();
      if (value !== undefined) return value;
      if (Date.now() > deadline) throw new Error(`Timed out waiting for ${what}`);
      await new Promise((r) => setTimeout(r, 25));
    }
  }

  it('places, matches, streams and syncs the book end to end', async () => {
    let aliceToken: string | null = null;
    let bobToken: string | null = null;
    const alice = new ApiClient({ baseUrl: BASE, getToken: () => aliceToken });
    const bob = new ApiClient({ baseUrl: BASE, getToken: () => bobToken });
    aliceToken = (await alice.login('alice', 'alice123')).accessToken;
    bobToken = (await bob.login('bob', 'bob123')).accessToken;

    const instrument = (await alice.instruments()).find((i) => i.symbol === SYMBOL)!;
    expect(instrument.tickSize).toBe('0.01');

    // Live feeds: anonymous public data + bob's private orders, with the real book sync logic.
    const publicStream = await connect(null);
    const bobStream = await connect(bobToken);
    let book: BookState = emptyBook(SYMBOL);
    const trades: Trade[] = [];
    const bobUpdates: Order[] = [];
    publicStream.subscribe<OrderBookMessage>(topics.orderBook(SYMBOL), (d) => { book = onDelta(book, d); });
    publicStream.subscribe<Trade>(topics.trades(SYMBOL), (t) => trades.push(t));
    bobStream.subscribe<Order>(topics.myOrders, (o) => bobUpdates.push(o));
    await new Promise((r) => setTimeout(r, 300)); // let the broker register the subscriptions
    book = onSnapshot(book, await alice.orderBook(SYMBOL, 500));

    // Trade at the last price (inside the ±10% band) or 3000 on a fresh exchange.
    const last = (await alice.trades(SYMBOL, 1))[0]?.price ?? '3000';
    const price = isMultipleOf(last, instrument.tickSize) ? last : '3000';

    const sell = await alice.placeOrder({ symbol: SYMBOL, side: 'SELL', type: 'LIMIT', price, quantity: '0.01' });
    const buy = await bob.placeOrder({ symbol: SYMBOL, side: 'BUY', type: 'LIMIT', price, quantity: '0.01' });

    expect(buy.order.status).toBe('FILLED');
    expect(buy.trades.length).toBeGreaterThan(0);
    expect(compareDecimal(buy.trades[0].price, price)).toBeLessThanOrEqual(0);

    // Public trade print and bob's private update arrive over WebSocket.
    const print = await until(() => trades.find((t) => t.tradeId === buy.trades[0].tradeId), 'trade print');
    expect(print.quantity).toBe(buy.trades[0].quantity);
    const update = await until(() => bobUpdates.find((o) => o.orderId === buy.order.orderId && o.status === 'FILLED'),
      "bob's FILLED update");
    expect(multiply(update.averagePrice!, '1')).toBe(buy.order.averagePrice);

    // The client-maintained book equals a fresh server snapshot.
    const fresh = onSnapshot(emptyBook(SYMBOL), await alice.orderBook(SYMBOL, 500));
    await until(() => (book.sequence >= fresh.sequence ? true : undefined), 'book to catch up');
    expect(topBids(book, 500)).toEqual(topBids(fresh, 500));
    expect(topAsks(book, 500)).toEqual(topAsks(fresh, 500));

    // Leave nothing behind (alice's sell may still rest if bob matched an older order first).
    if (sell.order.status === 'NEW' || sell.order.status === 'PARTIALLY_FILLED') {
      const current = (await alice.listOrders('OPEN')).find((o) => o.orderId === sell.order.orderId);
      if (current) await alice.cancelOrder(current.orderId);
    }
  }, 30_000);
});
