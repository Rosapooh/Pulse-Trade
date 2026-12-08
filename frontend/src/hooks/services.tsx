import { createContext, useContext, useEffect, useMemo, useState, useSyncExternalStore, type ReactNode } from 'react';
import type { ApiClient } from '../api/client';
import type { Session, SessionStore } from '../api/session';
import type { ConnectionStatus, MarketStream } from '../api/stream';

/** The REST operations the UI uses (an ApiClient, or a fake in tests). */
export type Api = Pick<ApiClient,
  'login' | 'register' | 'guest' | 'instruments' | 'orderBook' | 'trades' | 'referencePrice' | 'placeOrder' | 'listOrders' | 'cancelOrder' | 'account' | 'deposit'>;

export interface Services {
  api: Api;
  session: SessionStore;
  /** Creates a stream authenticated as the given user (null = anonymous, public topics only). */
  createStream: (token: string | null) => MarketStream;
}

const ServicesContext = createContext<Services | null>(null);

interface StreamContextValue {
  stream: MarketStream;
  status: ConnectionStatus;
  /** Increments on every successful (re)connect: live data may have been missed, so resync. */
  epoch: number;
}

const StreamContext = createContext<StreamContextValue | null>(null);

export function ServicesProvider({ services, children }: { services: Services; children: ReactNode }) {
  return (
    <ServicesContext.Provider value={services}>
      <StreamProvider>{children}</StreamProvider>
    </ServicesContext.Provider>
  );
}

/**
 * One WebSocket per logged-in identity: logging in or out replaces it.
 *
 * The stream is created inside the effect (not in render/useMemo) so that every effect run owns
 * exactly the stream it closes. Under React StrictMode effects run twice on mount; a memoized
 * stream would be closed by the first cleanup and then reused, dead.
 */
function StreamProvider({ children }: { children: ReactNode }) {
  const { createStream } = useServices();
  const token = useSession()?.token ?? null;
  const [stream, setStream] = useState<MarketStream | null>(null);
  const [status, setStatus] = useState<ConnectionStatus>('connecting');
  const [epoch, setEpoch] = useState(0);

  useEffect(() => {
    const s = createStream(token);
    setStream(s);
    setStatus(s.status());
    const off = s.onStatus((next) => {
      setStatus(next);
      if (next === 'connected') {
        setEpoch((e) => e + 1);
      }
    });
    return () => {
      off();
      s.close();
    };
  }, [createStream, token]);

  const value = useMemo(() => (stream ? { stream, status, epoch } : null), [stream, status, epoch]);
  if (!value) {
    return null; // first render only, before the effect has created the stream
  }
  return <StreamContext.Provider value={value}>{children}</StreamContext.Provider>;
}

export function useServices(): Services {
  const services = useContext(ServicesContext);
  if (!services) {
    throw new Error('useServices must be used inside <ServicesProvider>');
  }
  return services;
}

export function useStream(): StreamContextValue {
  const value = useContext(StreamContext);
  if (!value) {
    throw new Error('useStream must be used inside <ServicesProvider>');
  }
  return value;
}

export function useSession(): Session | null {
  const { session } = useServices();
  return useSyncExternalStore(session.subscribe, session.get);
}
