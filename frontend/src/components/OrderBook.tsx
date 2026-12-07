import type { PriceLevel } from '../api/types';
import { useOrderBook } from '../hooks/useMarketData';
import { add, multiply, subtract } from '../lib/decimal';
import { topAsks, topBids, type BookState } from '../lib/orderBook';

interface Props {
  symbol: string;
  depth?: number;
  /** Clicking a level suggests its price for the order form. */
  onPriceSelect?: (price: string) => void;
  /** Direction of the latest trade, to colour the mid price. */
  lastTick?: 'up' | 'down' | 'flat';
}

interface Row {
  level: PriceLevel;
  total: string; // cumulative size from the best price outwards
}

/** The order book wired to live data (subscribes and fetches on its own). */
export function OrderBook(props: Props) {
  const { book, error } = useOrderBook(props.symbol, 50);
  return <OrderBookView {...props} book={book} error={error} />;
}

/** The order book for data the caller already has (the App shares one book with the depth chart). */
export function OrderBookView({ symbol, depth = 12, onPriceSelect, lastTick = 'flat', book, error }:
  Props & { book: BookState; error: string | null }) {
  const bids = cumulative(topBids(book, depth));
  const asks = cumulative(topAsks(book, depth));
  const maxTotal = Math.max(1e-12, Number(bids.at(-1)?.total ?? 0), Number(asks.at(-1)?.total ?? 0));
  const bestBid = bids[0]?.level.price;
  const bestAsk = asks[0]?.level.price;
  const spread = bestBid && bestAsk ? subtract(bestAsk, bestBid) : null;
  const mid = bestBid && bestAsk ? multiply(add(bestBid, bestAsk), '0.5') : null;
  const spreadPct = spread && mid ? ((Number(spread) / Number(mid)) * 100).toFixed(3) : null;
  const [base, quote] = symbol.split('-');

  return (
    <section className="panel book" aria-label="Order book">
      <div className="panel-header">
        <h2>Order book</h2>
        {!book.synced && !error && <span className="muted small">Loading…</span>}
      </div>
      {error && <p role="alert" className="error">{error}</p>}
      <table className="book-table">
        <thead>
          <tr><th>Price ({quote})</th><th>Size ({base})</th><th>Total</th></tr>
        </thead>
        <tbody aria-label="Asks">
          {[...asks].reverse().map((r) => (
            <BookRow key={`a${r.level.price}`} row={r} side="ask" maxTotal={maxTotal} onSelect={onPriceSelect} />
          ))}
          {asks.length === 0 && book.synced && <tr className="book-empty"><td colSpan={3}>No sell orders</td></tr>}
        </tbody>
        <tbody>
          <tr className="book-mid">
            <td colSpan={3}>
              <span className={`mid-price tick-${lastTick}`}>{mid ?? '—'}</span>
              <span className="spread" aria-label="Spread">
                {spread === null ? 'No spread' : `Spread ${spread}`}{spreadPct && <span className="muted"> · {spreadPct}%</span>}
              </span>
            </td>
          </tr>
        </tbody>
        <tbody aria-label="Bids">
          {bids.map((r) => (
            <BookRow key={`b${r.level.price}`} row={r} side="bid" maxTotal={maxTotal} onSelect={onPriceSelect} />
          ))}
          {bids.length === 0 && book.synced && <tr className="book-empty"><td colSpan={3}>No buy orders</td></tr>}
        </tbody>
      </table>
    </section>
  );
}

function cumulative(levels: PriceLevel[]): Row[] {
  let total = '0';
  return levels.map((level) => {
    total = add(total, level.quantity);
    return { level, total };
  });
}

function BookRow({ row, side, maxTotal, onSelect }: {
  row: Row;
  side: 'bid' | 'ask';
  maxTotal: number;
  onSelect?: (price: string) => void;
}) {
  const width = `${Math.min(100, (Number(row.total) / maxTotal) * 100)}%`;
  const { level } = row;
  return (
    <tr className={`level ${side}`} onClick={() => onSelect?.(level.price)}
        title={`${level.orderCount} order${level.orderCount === 1 ? '' : 's'} · click to use this price`}>
      <td className="price num">
        <span className="depth-bar" style={{ width }} aria-hidden="true" />
        {level.price}
      </td>
      {/* keyed on the quantity: a change remounts the cell, which replays the flash animation */}
      <td className="num"><span key={level.quantity} className="flash">{level.quantity}</span></td>
      <td className="num muted">{row.total}</td>
    </tr>
  );
}
