import { Client, type IMessage } from '@stomp/stompjs';

export type ConnectionStatus = 'connecting' | 'connected' | 'disconnected';

/**
 * Live data over STOMP. Components depend on this interface (not on @stomp/stompjs), so
 * tests can substitute a fake.
 */
export interface MarketStream {
  /** Subscribes now if connected, and again after every reconnect. Returns an unsubscribe function. */
  subscribe<T>(destination: string, onMessage: (message: T) => void): () => void;
  /** Status changes. Each transition to 'connected' means earlier live data may have been missed. */
  onStatus(listener: (status: ConnectionStatus) => void): () => void;
  status(): ConnectionStatus;
  close(): void;
}

export const topics = {
  orderBook: (symbol: string) => `/topic/orderbook.${symbol}`,
  trades: (symbol: string) => `/topic/trades.${symbol}`,
  reference: (symbol: string) => `/topic/reference.${symbol}`,
  myOrders: '/user/queue/orders',
  myAccount: '/user/queue/account',
} as const;

/** ws(s)://<current host>/ws, which the Vite dev proxy forwards to the backend. */
export function defaultWebSocketUrl(): string {
  const scheme = window.location.protocol === 'https:' ? 'wss' : 'ws';
  return `${scheme}://${window.location.host}/ws`;
}

interface Subscription {
  destination: string;
  onMessage: (message: unknown) => void;
  stomp?: { unsubscribe(): void };
}

/**
 * {@link MarketStream} over @stomp/stompjs. Keeps a registry of subscriptions and re-creates
 * them on every (re)connect; the STOMP client handles reconnecting with a delay.
 */
export class StompMarketStream implements MarketStream {
  private readonly client: Client;
  private readonly subscriptions = new Set<Subscription>();
  private readonly statusListeners = new Set<(s: ConnectionStatus) => void>();
  private current: ConnectionStatus = 'connecting';

  constructor(options: { url?: string; token?: string | null; reconnectDelayMs?: number } = {}) {
    this.client = new Client({
      brokerURL: options.url ?? defaultWebSocketUrl(),
      connectHeaders: options.token ? { Authorization: `Bearer ${options.token}` } : {},
      reconnectDelay: options.reconnectDelayMs ?? 2000,
      heartbeatIncoming: 0,
      heartbeatOutgoing: 0,
      onConnect: () => {
        this.subscriptions.forEach((s) => this.activate(s));
        this.setStatus('connected');
      },
      onWebSocketClose: () => this.setStatus(this.client.active ? 'connecting' : 'disconnected'),
      onStompError: (frame) => {
        console.warn('STOMP error:', frame.headers.message);
      },
    });
    this.client.activate();
  }

  subscribe<T>(destination: string, onMessage: (message: T) => void): () => void {
    const sub: Subscription = { destination, onMessage: onMessage as (m: unknown) => void };
    this.subscriptions.add(sub);
    if (this.client.connected) {
      this.activate(sub);
    }
    return () => {
      this.subscriptions.delete(sub);
      if (this.client.connected) {
        sub.stomp?.unsubscribe();
      }
    };
  }

  onStatus(listener: (status: ConnectionStatus) => void): () => void {
    this.statusListeners.add(listener);
    return () => this.statusListeners.delete(listener);
  }

  status(): ConnectionStatus {
    return this.current;
  }

  close(): void {
    this.subscriptions.clear();
    void this.client.deactivate();
    this.setStatus('disconnected');
  }

  private activate(sub: Subscription): void {
    sub.stomp = this.client.subscribe(sub.destination, (msg: IMessage) => {
      try {
        sub.onMessage(JSON.parse(msg.body));
      } catch (e) {
        console.error('Bad message on', sub.destination, e);
      }
    });
  }

  private setStatus(status: ConnectionStatus): void {
    if (status === this.current) {
      return;
    }
    this.current = status;
    this.statusListeners.forEach((l) => l(status));
  }
}
