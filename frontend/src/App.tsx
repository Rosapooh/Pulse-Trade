import { useEffect, useMemo, useRef, useState } from 'react';
import type { Order } from './api/types';
import { AlertsPanel } from './components/AlertsPanel';
import { Header } from './components/Header';
import { PulseLine } from './components/Icons';
import { LoginForm } from './components/LoginForm';
import { MarketPulse } from './components/MarketPulse';
import { MyOrders } from './components/MyOrders';
import { OrderBookView } from './components/OrderBook';
import { OrderForm } from './components/OrderForm';
import { Portfolio } from './components/Portfolio';
import { PriceChart } from './components/PriceChart';
import { TickerBar } from './components/TickerBar';
import { ToastProvider, useNotify } from './components/Toasts';
import { TradeHistory } from './components/TradeHistory';
import { useSession } from './hooks/services';
import {
  useAccount, useInstruments, useMyOrders, useOrderBook, useReferencePrices, useTrades,
} from './hooks/useMarketData';
import { usePulseAlerts } from './hooks/usePulseAlerts';
import { marketPulse } from './lib/marketPulse';
import { marketStats } from './lib/marketStats';
import { newFills } from './lib/orders';

/**
 * Layout:  ticker bar
 *          order book · market pulse · alerts | chart (price/depth) · portfolio · my orders | order entry · trades
 * Market data and alerts are public; trading, portfolio and "my orders" appear after signing in.
 */
export default function App() {
  return (
    <ToastProvider>
      <PulseTrade />
    </ToastProvider>
  );
}

function PulseTrade() {
  const { instruments, error } = useInstruments();
  const session = useSession();
  const [chosen, setChosen] = useState<string | null>(null);
  const [suggestedPrice, setSuggestedPrice] = useState<{ price: string; nonce: number }>();
  const myOrders = useMyOrders();
  const { account, update: updateAccount } = useAccount();

  const symbol = chosen ?? instruments[0]?.symbol ?? null;
  const instrument = instruments.find((i) => i.symbol === symbol);
  const trades = useTrades(symbol ?? '', 200);
  const { book, error: bookError } = useOrderBook(symbol ?? '', 50);
  const symbols = useMemo(() => instruments.map((i) => i.symbol), [instruments]);
  const depositAssets = useMemo(() => ['USD', ...new Set(symbols.map((s) => s.split('-')[0]))], [symbols]);
  const references = useReferencePrices(symbols);
  const reference = symbol ? references[symbol] ?? null : null;
  const bpm = marketPulse(trades, Date.now()).bpm;
  const bpmBySymbol = useMemo(() => (symbol ? { [symbol]: bpm } : {}), [symbol, bpm]);
  const alerts = usePulseAlerts(references, bpmBySymbol);
  useFillNotifications(myOrders.orders);

  const available = useMemo(() => {
    if (!account || !symbol) return null;
    const [base, quote] = symbol.split('-');
    const find = (asset: string) => account.balances.find((b) => b.asset === asset)?.available ?? '0';
    return { base: find(base), quote: find(quote) };
  }, [account, symbol]);

  if (error) {
    return <main className="center"><p role="alert" className="error">Cannot load instruments: {error}</p></main>;
  }
  if (!symbol || !instrument) {
    return (
      <main className="center">
        <div className="loader" role="status" aria-label="Loading">
          <PulseLine className="loader-line" />
          <span className="muted small">Finding the pulse of the market…</span>
        </div>
      </main>
    );
  }

  return (
    <div className="app">
      <Header />
      <TickerBar instruments={instruments} symbol={symbol} trades={trades} reference={reference} references={references}
                 onSymbolChange={(s) => {
        setChosen(s);
        setSuggestedPrice(undefined);
      }} />
      <main className="layout">
        <div className="column">
          <OrderBookView symbol={symbol} book={book} error={bookError} lastTick={marketStats(trades)?.tick}
                         onPriceSelect={(price) => setSuggestedPrice({ price, nonce: Date.now() })} />
          <MarketPulse trades={trades} />
          <AlertsPanel instruments={instruments} symbol={symbol} alerts={alerts.alerts}
                       onAdd={alerts.add} onRemove={alerts.remove} onRearm={alerts.rearm} />
        </div>
        <div className="column center-column">
          <PriceChart symbol={symbol} trades={trades} book={book} />
          {session && <Portfolio account={account} assets={depositAssets} onDeposited={updateAccount} />}
          {session && <MyOrders orders={myOrders.orders} error={myOrders.error} onCancel={myOrders.cancel} />}
        </div>
        <div className="column side-column">
          {session
            ? <OrderForm key={symbol} instrument={instrument} suggestedPrice={suggestedPrice} onPlaced={myOrders.record}
                         referencePrice={reference?.price ?? marketStats(trades)?.last} available={available} />
            : <LoginForm />}
          <TradeHistory symbol={symbol} trades={trades} />
        </div>
      </main>
      <footer className="footer">
        <span><span className="wordmark-pulse">Pulse</span> Trade</span>
        <span className="muted">Index prices from Coinbase · Simulated trading, no real money</span>
      </footer>
    </div>
  );
}

/** Toast when a resting order of yours fills later (pushed over the WebSocket). */
function useFillNotifications(orders: Order[]) {
  const notify = useNotify();
  const previous = useRef(new Map<number, string>());

  useEffect(() => {
    for (const { order, filled } of newFills(previous.current, orders)) {
      const verb = order.side === 'BUY' ? 'Bought' : 'Sold';
      notify({
        kind: order.side === 'BUY' ? 'buy' : 'sell',
        title: order.status === 'FILLED' ? `Order #${order.orderId} filled` : `Order #${order.orderId} partially filled`,
        detail: `${verb} ${filled} ${order.symbol.split('-')[0]}${order.averagePrice ? ` · avg ${order.averagePrice}` : ''}`,
      });
    }
    previous.current = new Map(orders.map((o) => [o.orderId, o.filledQuantity]));
  }, [orders, notify]);
}
