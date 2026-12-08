import { act, render } from '@testing-library/react';
import type { ReactElement, ReactNode } from 'react';
import { vi, type Mock } from 'vitest';
import { SessionStore } from '../api/session';
import type { ConnectionStatus, MarketStream } from '../api/stream';
import type { Instrument, Order, OrderBookMessage, Trade } from '../api/types';
import { ServicesProvider, type Api, type Services } from '../hooks/services';

/** A MarketStream the test drives by hand: connect it, push messages, inspect subscriptions. */
export class FakeStream implements MarketStream {
  readonly handlers = new Map<string, Set<(m: unknown) => void>>();
  private readonly listeners = new Set<(s: ConnectionStatus) => void>();
  private current: ConnectionStatus;
  closed = false;

  constructor(readonly token: string | null, initial: ConnectionStatus = 'connected') {
    this.current = initial;
  }

  subscribe<T>(destination: string, onMessage: (message: T) => void): () => void {
    const set = this.handlers.get(destination) ?? new Set();
    set.add(onMessage as (m: unknown) => void);
    this.handlers.set(destination, set);
    return () => set.delete(onMessage as (m: unknown) => void);
  }

  onStatus(listener: (status: ConnectionStatus) => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  status(): ConnectionStatus {
    return this.current;
  }

  close(): void {
    this.closed = true;
  }

  /** Delivers a message to every subscriber of the destination (inside act()). */
  emit(destination: string, message: unknown): void {
    act(() => this.handlers.get(destination)?.forEach((h) => h(message)));
  }

  setStatus(status: ConnectionStatus): void {
    act(() => {
      this.current = status;
      this.listeners.forEach((l) => l(status));
    });
  }

  isSubscribed(destination: string): boolean {
    return (this.handlers.get(destination)?.size ?? 0) > 0;
  }
}

export type FakeApi = { [K in keyof Api]: Mock };

export function fakeApi(overrides: Partial<FakeApi> = {}): FakeApi {
  return {
    login: vi.fn().mockResolvedValue({ accessToken: 'token-alice', tokenType: 'Bearer', expiresIn: 3600 }),
    register: vi.fn().mockResolvedValue({ accessToken: 'token-new', tokenType: 'Bearer', expiresIn: 3600 }),
    guest: vi.fn().mockResolvedValue({ username: 'guest-abc234', password: 'guest-secret', accessToken: 'token-guest',
      tokenType: 'Bearer', expiresIn: 3600 }),
    instruments: vi.fn().mockResolvedValue([BTC, ETH]),
    orderBook: vi.fn().mockImplementation((symbol: string) => Promise.resolve(book(symbol, 0))),
    trades: vi.fn().mockResolvedValue([]),
    referencePrice: vi.fn().mockImplementation((symbol: string) => Promise.resolve(
      { symbol, price: symbol === 'BTC-USD' ? '50000' : '3000', source: 'coinbase', timestamp: '2026-12-07T10:00:00Z', stale: false })),
    placeOrder: vi.fn(),
    listOrders: vi.fn().mockResolvedValue([]),
    cancelOrder: vi.fn(),
    account: vi.fn().mockResolvedValue(ACCOUNT),
    deposit: vi.fn(),
    ...overrides,
  };
}

export interface Harness {
  api: FakeApi;
  session: SessionStore;
  /** Every stream created so far; the last one is the live one. */
  streams: FakeStream[];
  stream: () => FakeStream;
}

export function renderWithServices(ui: ReactElement, options: { api?: FakeApi; signedInAs?: string } = {}) {
  const api = options.api ?? fakeApi();
  const session = new SessionStore();
  if (options.signedInAs) {
    session.set({ username: options.signedInAs, token: `token-${options.signedInAs}`, expiresAt: Date.now() + 3_600_000 });
  }
  const streams: FakeStream[] = [];
  const services: Services = {
    api,
    session,
    createStream: (token) => {
      const s = new FakeStream(token);
      streams.push(s);
      return s;
    },
  };
  // As a wrapper (not part of `ui`) so rerender() keeps the providers.
  const wrapper = ({ children }: { children: ReactNode }) => <ServicesProvider services={services}>{children}</ServicesProvider>;
  const result = render(ui, { wrapper });
  const harness: Harness = { api, session, streams, stream: () => streams[streams.length - 1] };
  return { ...result, ...harness };
}

// ---------------------------------------------------------------- fixtures

export const ACCOUNT = {
  account: 'alice',
  balances: [
    { asset: 'USD', total: '100000', available: '75000', held: '25000', priceUsd: '1', valueUsd: '100000' },
    { asset: 'BTC', total: '1', available: '0.6', held: '0.4', priceUsd: '50000', valueUsd: '50000' },
  ],
  totalValueUsd: '150000', startingValueUsd: '149000', pnlUsd: '1000',
};

export const BTC: Instrument = {
  symbol: 'BTC-USD', tickSize: '0.01', lotSize: '0.0001', status: 'ACTIVE',
  maxOrderQuantity: '100', maxOrderNotional: '5000000', priceBandPercent: '10',
};

export const ETH: Instrument = {
  symbol: 'ETH-USD', tickSize: '0.01', lotSize: '0.001', status: 'ACTIVE',
  maxOrderQuantity: '1000', maxOrderNotional: '2000000', priceBandPercent: '10',
};

export function book(symbol: string, sequence: number,
                     bids: [string, string][] = [], asks: [string, string][] = []): OrderBookMessage {
  return {
    symbol,
    sequence,
    bids: bids.map(([price, quantity]) => ({ price, quantity, orderCount: 1 })),
    asks: asks.map(([price, quantity]) => ({ price, quantity, orderCount: 1 })),
  };
}

export function trade(tradeId: number, price: string, quantity: string, takerSide: 'BUY' | 'SELL' = 'BUY',
                      symbol = 'BTC-USD'): Trade {
  return { tradeId, symbol, price, quantity, takerSide, timestamp: '2026-12-06T10:00:00Z' };
}

export function order(patch: Partial<Order> & { orderId: number }): Order {
  return {
    symbol: 'BTC-USD', side: 'BUY', type: 'LIMIT', timeInForce: 'GTC', price: '50000', quantity: '1',
    filledQuantity: '0', remainingQuantity: '1', averagePrice: null, status: 'NEW', cancelReason: null,
    createdAt: '2026-12-06T10:00:00Z', updatedAt: '2026-12-06T10:00:00Z',
    ...patch,
  };
}
