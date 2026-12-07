import type { Trade } from '../api/types';
import { formatTime } from '../lib/format';
import { InboxIcon } from './Icons';

/** The public trade tape. Trades come from the App (shared with the chart and ticker). */
export function TradeHistory({ symbol, trades, limit = 40 }: { symbol: string; trades: Trade[]; limit?: number }) {
  const [base, quote] = symbol.split('-');
  const shown = trades.slice(0, limit);

  return (
    <section className="panel trades" aria-label="Recent trades">
      <div className="panel-header">
        <h2>Recent trades</h2>
      </div>
      {shown.length === 0 ? (
        <div className="empty-state compact">
          <InboxIcon />
          <p>No trades yet</p>
        </div>
      ) : (
        <table className="trades-table">
          <thead>
            <tr><th>Price ({quote})</th><th>Size ({base})</th><th>Time</th></tr>
          </thead>
          <tbody>
            {shown.map((t) => (
              <tr key={t.tradeId} className={`trade-row ${t.takerSide === 'BUY' ? 'buy' : 'sell'}`}
                  aria-label={`Trade ${t.tradeId}: ${t.takerSide === 'BUY' ? 'buy' : 'sell'} ${t.quantity} at ${t.price}`}>
                <td className="price num">{t.price}</td>
                <td className="num">{t.quantity}</td>
                <td className="num muted">{formatTime(t.timestamp)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
