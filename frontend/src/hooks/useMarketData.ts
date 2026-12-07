import { useCallback, useEffect, useReducer, useState } from 'react';
import { ApiError } from '../api/client';
import { topics } from '../api/stream';
import type { Account, Instrument, Order, OrderBookMessage, ReferencePrice, Trade } from '../api/types';
import { emptyBook, onDelta, onSnapshot, resetSync, type BookState } from '../lib/orderBook';
import { mergeTrades, upsertOrder, upsertOrders } from '../lib/orders';
import { useServices, useSession, useStream } from './services';

export function useInstruments() {
  const { api } = useServices();
  const [instruments, setInstruments] = useState<Instrument[]>([]);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    api.instruments()
      .then((list) => !cancelled && setInstruments(list))
      .catch((e: unknown) => !cancelled && setError(message(e)));
    return () => {
      cancelled = true;
    };
  }, [api]);

  return { instruments, error };
}

type BookAction =
  | { type: 'init'; symbol: string }
  | { type: 'resync' }
  | { type: 'delta'; delta: OrderBookMessage }
  | { type: 'snapshot'; snapshot: OrderBookMessage };

function bookReducer(state: BookState, action: BookAction): BookState {
  switch (action.type) {
    case 'init':
      return emptyBook(action.symbol);
    case 'resync':
      return resetSync(state);
    case 'delta':
      return onDelta(state, action.delta);
    case 'snapshot':
      return onSnapshot(state, action.snapshot);
  }
}

/**
 * Live L2 book: subscribe to deltas first, then fetch a snapshot; resync after every reconnect.
 * See lib/orderBook.ts for the sequencing rules.
 */
export function useOrderBook(symbol: string, depth = 20) {
  const { api } = useServices();
  const { stream, epoch } = useStream();
  const [book, dispatch] = useReducer(bookReducer, symbol, emptyBook);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    dispatch({ type: 'init', symbol });
    if (!symbol) {
      return; // instruments not loaded yet
    }
    return stream.subscribe<OrderBookMessage>(topics.orderBook(symbol), (delta) => dispatch({ type: 'delta', delta }));
  }, [stream, symbol]);

  useEffect(() => {
    if (!symbol) {
      return;
    }
    let cancelled = false;
    dispatch({ type: 'resync' });
    api.orderBook(symbol, depth)
      .then((snapshot) => {
        if (!cancelled) {
          dispatch({ type: 'snapshot', snapshot });
          setError(null);
        }
      })
      .catch((e: unknown) => !cancelled && setError(message(e)));
    return () => {
      cancelled = true;
    };
  }, [api, symbol, depth, epoch, stream]);

  return { book, error };
}

/** Recent trades: REST history merged with live prints (deduplicated by tradeId). */
export function useTrades(symbol: string, limit = 50) {
  const { api } = useServices();
  const { stream, epoch } = useStream();
  const [trades, setTrades] = useState<Trade[]>([]);

  useEffect(() => {
    setTrades([]);
    if (!symbol) {
      return; // instruments not loaded yet
    }
    return stream.subscribe<Trade>(topics.trades(symbol), (t) => {
      if (t.symbol === symbol) {
        setTrades((current) => mergeTrades(current, [t], limit));
      }
    });
  }, [stream, symbol, limit]);

  useEffect(() => {
    if (!symbol) {
      return;
    }
    let cancelled = false;
    api.trades(symbol, limit)
      .then((history) => !cancelled && setTrades((current) => mergeTrades(current, history, limit)))
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, [api, symbol, limit, epoch, stream]);

  return trades;
}

/** The logged-in user's orders: REST list merged with private live updates. */
export function useMyOrders() {
  const { api } = useServices();
  const { stream, epoch } = useStream();
  const session = useSession();
  const [orders, setOrders] = useState<Order[]>([]);
  const [error, setError] = useState<string | null>(null);
  const token = session?.token ?? null;

  useEffect(() => {
    setOrders([]);
    if (!token) {
      return;
    }
    return stream.subscribe<Order>(topics.myOrders, (o) => setOrders((current) => upsertOrder(current, o)));
  }, [stream, token]);

  useEffect(() => {
    if (!token) {
      return;
    }
    let cancelled = false;
    api.listOrders('ALL', 100)
      .then((list) => !cancelled && setOrders((current) => upsertOrders(current, list)))
      .catch((e: unknown) => !cancelled && setError(message(e)));
    return () => {
      cancelled = true;
    };
  }, [api, token, epoch, stream]);

  const record = useCallback((order: Order) => setOrders((current) => upsertOrder(current, order)), []);

  const cancel = useCallback(async (orderId: number) => {
    setError(null);
    try {
      record(await api.cancelOrder(orderId));
    } catch (e) {
      setError(message(e));
    }
  }, [api, record]);

  return { orders, error, cancel, record };
}

export function message(e: unknown): string {
  if (e instanceof ApiError) {
    return e.message;
  }
  return e instanceof Error ? e.message : String(e);
}

/**
 * Live real-world reference (index) prices for several symbols: REST once, then pushed on every
 * refresh over WebSocket. Used by the ticker, the order form's price band and Pulse Alerts.
 */
export function useReferencePrices(symbols: string[]): Record<string, ReferencePrice> {
  const { api } = useServices();
  const { stream, epoch } = useStream();
  const [prices, setPrices] = useState<Record<string, ReferencePrice>>({});
  const key = symbols.join(',');

  useEffect(() => {
    const offs = symbols.map((symbol) => stream.subscribe<ReferencePrice>(topics.reference(symbol), (r) => {
      setPrices((current) => ({ ...current, [r.symbol]: r }));
    }));
    return () => offs.forEach((off) => off());
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [stream, key]);

  useEffect(() => {
    let cancelled = false;
    for (const symbol of symbols) {
      api.referencePrice(symbol)
        .then((r) => !cancelled && setPrices((current) => (current[symbol] ? current : { ...current, [symbol]: r })))
        .catch(() => {});
    }
    return () => {
      cancelled = true;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [api, key, epoch, stream]);

  return prices;
}

/** The signed-in user's balances: REST on login/reconnect, then pushed after every change. */
/**
 * The signed-in user's portfolio, kept live from /user/queue/account. {@code update} applies a
 * fresher copy the caller already has (e.g. the response to a deposit).
 */
export function useAccount(): { account: Account | null; update: (account: Account) => void } {
  const { api } = useServices();
  const { stream, epoch } = useStream();
  const token = useSession()?.token ?? null;
  const [account, setAccount] = useState<Account | null>(null);

  useEffect(() => {
    setAccount(null);
    if (!token) {
      return;
    }
    return stream.subscribe<Account>(topics.myAccount, setAccount);
  }, [stream, token]);

  useEffect(() => {
    if (!token) {
      return;
    }
    let cancelled = false;
    api.account().then((a) => !cancelled && setAccount(a)).catch(() => {});
    return () => {
      cancelled = true;
    };
  }, [api, token, epoch, stream]);

  return { account, update: setAccount };
}
