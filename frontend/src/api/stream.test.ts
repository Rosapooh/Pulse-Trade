import { beforeEach, describe, expect, it, vi } from 'vitest';
import { defaultWebSocketUrl, StompMarketStream, topics } from './stream';

// A stand-in for @stomp/stompjs' Client that the test drives: connect, drop, deliver frames.
// Defined in vi.hoisted() because vi.mock() is hoisted above everything else in the file.
const { FakeClient, clients } = vi.hoisted(() => {
  interface FakeSub { destination: string; callback: (msg: { body: string }) => void; unsubscribe: () => void }
  const clients: InstanceType<typeof FakeClient>[] = [];

  class FakeClient {
    connected = false;
    active = false;
    subs: (FakeSub & { unsubscribe: ReturnType<typeof vi.fn> })[] = [];
    constructor(readonly config: Record<string, any>) {
      clients.push(this);
    }
    activate() { this.active = true; }
    deactivate() { this.active = false; this.connected = false; return Promise.resolve(); }
    subscribe(destination: string, callback: FakeSub['callback']) {
      const sub = { destination, callback, unsubscribe: vi.fn() };
      this.subs.push(sub);
      return sub;
    }
    // --- test controls ---
    connect() { this.connected = true; this.config.onConnect(); }
    drop() { this.connected = false; this.config.onWebSocketClose(); }
    deliver(destination: string, body: string) {
      this.subs.filter((s) => s.destination === destination).forEach((s) => s.callback({ body }));
    }
  }
  return { FakeClient, clients };
});

vi.mock('@stomp/stompjs', () => ({ Client: FakeClient }));

const client = () => clients[clients.length - 1];

describe('StompMarketStream', () => {
  beforeEach(() => {
    clients.length = 0;
  });

  it('activates with the bearer token in the CONNECT headers', () => {
    new StompMarketStream({ url: 'ws://x/ws', token: 'jwt' });

    expect(client().active).toBe(true);
    expect(client().config.brokerURL).toBe('ws://x/ws');
    expect(client().config.connectHeaders).toEqual({ Authorization: 'Bearer jwt' });
  });

  it('connects anonymously without a token', () => {
    new StompMarketStream({ url: 'ws://x/ws', token: null });
    expect(client().config.connectHeaders).toEqual({});
  });

  it('defers subscriptions until connected, then delivers parsed JSON', () => {
    const stream = new StompMarketStream({ url: 'ws://x/ws' });
    const received: unknown[] = [];
    stream.subscribe(topics.trades('BTC-USD'), (m) => received.push(m));
    expect(client().subs).toHaveLength(0);

    client().connect();
    client().deliver('/topic/trades.BTC-USD', '{"tradeId":1}');

    expect(received).toEqual([{ tradeId: 1 }]);
  });

  it('re-subscribes everything after a reconnect (the server forgets subscriptions)', () => {
    const stream = new StompMarketStream({ url: 'ws://x/ws' });
    const received: unknown[] = [];
    stream.subscribe(topics.orderBook('BTC-USD'), (m) => received.push(m));
    client().connect();
    client().active = true;

    client().drop();
    expect(stream.status()).toBe('connecting');
    client().connect();

    expect(client().subs.filter((s) => s.destination === '/topic/orderbook.BTC-USD')).toHaveLength(2);
    client().deliver('/topic/orderbook.BTC-USD', '{"sequence":5}');
    expect(received).toContainEqual({ sequence: 5 });
  });

  it('reports status transitions, connecting → connected → connecting → disconnected', () => {
    const stream = new StompMarketStream({ url: 'ws://x/ws' });
    const seen: string[] = [];
    stream.onStatus((s) => seen.push(s));

    client().connect();
    client().active = true;
    client().drop();
    stream.close();

    expect(seen).toEqual(['connected', 'connecting', 'disconnected']);
  });

  it('unsubscribe stops delivery and removes the subscription from future reconnects', () => {
    const stream = new StompMarketStream({ url: 'ws://x/ws' });
    const received: unknown[] = [];
    client().connect();
    const off = stream.subscribe(topics.myOrders, (m) => received.push(m));

    off();
    expect(client().subs[0].unsubscribe).toHaveBeenCalled();
    client().drop();
    client().connect();
    expect(client().subs.filter((s) => s.destination === '/user/queue/orders')).toHaveLength(1); // not re-added
  });

  it('survives a malformed message without breaking the subscription', () => {
    const errors = vi.spyOn(console, 'error').mockImplementation(() => {});
    const stream = new StompMarketStream({ url: 'ws://x/ws' });
    const received: unknown[] = [];
    stream.subscribe(topics.trades('BTC-USD'), (m) => received.push(m));
    client().connect();

    client().deliver('/topic/trades.BTC-USD', '{not json');
    client().deliver('/topic/trades.BTC-USD', '{"tradeId":2}');

    expect(received).toEqual([{ tradeId: 2 }]);
    expect(errors).toHaveBeenCalled();
    errors.mockRestore();
  });

  it('logs STOMP errors (e.g. a refused subscription) instead of throwing', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    new StompMarketStream({ url: 'ws://x/ws' });

    client().config.onStompError({ headers: { message: 'Authentication required' } });

    expect(warn).toHaveBeenCalledWith('STOMP error:', 'Authentication required');
    warn.mockRestore();
  });

  it('derives the WebSocket URL from the page origin', () => {
    expect(defaultWebSocketUrl()).toBe(`ws://${window.location.host}/ws`);
  });
});
