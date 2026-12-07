import type { Instrument, ReferencePrice, Trade } from '../api/types';
import { formatPercent, marketStats } from '../lib/marketStats';
import { ArrowDown, ArrowUp, CoinBadge } from './Icons';

interface Props {
  instruments: Instrument[];
  symbol: string;
  onSymbolChange: (symbol: string) => void;
  trades: Trade[];
  /** Live real-world price (e.g. from Coinbase): the anchor of the price band and market maker. */
  reference?: ReferencePrice | null;
  /** Live index prices of every market, shown on its tab. */
  references?: Record<string, ReferencePrice>;
}

const SOURCE_NAMES: Record<string, string> = { coinbase: 'Coinbase', configured: 'Configured' };

/** Instrument switcher plus live statistics over the recent trades window. */
export function TickerBar({ instruments, symbol, onSymbolChange, trades, reference, references = {} }: Props) {
  const stats = marketStats(trades);
  const [base, quote] = symbol.split('-');
  const direction = stats && stats.changePercent < 0 ? 'down' : 'up';

  return (
    <section className="ticker" aria-label="Market summary">
      <div className="instrument-tabs" role="group" aria-label="Instrument">
        {instruments.map((i) => (
          <button key={i.symbol} type="button" className="instrument-tab" aria-pressed={i.symbol === symbol}
                  onClick={() => onSymbolChange(i.symbol)}>
            <CoinBadge symbol={i.symbol} />
            <span className="tab-text">
              <span>{i.symbol.replace('-', '/')}</span>
              {references[i.symbol] && <span className="tab-price num">{references[i.symbol].price}</span>}
            </span>
            {i.status === 'HALTED' && <span className="badge badge-warn">Halted</span>}
          </button>
        ))}
      </div>

      <div className="ticker-stats">
        <div className={`ticker-last tick-${stats?.tick ?? 'flat'}`} aria-label="Last price">
          {stats ? (
            <>
              {stats.tick === 'up' && <ArrowUp size={18} />}
              {stats.tick === 'down' && <ArrowDown size={18} />}
              {/* keyed on the price: every change remounts it and replays the pulse */}
              <span key={stats.last} className="num price-pulse">{stats.last}</span>
              <span className="unit">{quote}</span>
            </>
          ) : <span className="muted">No trades yet</span>}
        </div>
        <div className="stat index-price" aria-label="Index price">
          <span className="stat-label">
            Index · {reference ? SOURCE_NAMES[reference.source] ?? reference.source : '—'}
            {reference && <span className={`live-dot${reference.stale ? ' stale' : ''}`}
                                 title={reference.stale ? 'Feed delayed: showing the last known price' : 'Live'} />}
          </span>
          <span className="stat-value num">{reference?.price ?? '—'}</span>
        </div>
        <Stat label="Change" value={stats ? `${stats.change} (${formatPercent(stats.changePercent)})` : '—'}
              className={stats ? (direction === 'down' ? 'sell' : 'buy') : ''} />
        <Stat label="High" value={stats?.high ?? '—'} />
        <Stat label="Low" value={stats?.low ?? '—'} />
        <Stat label={`Volume (${base})`} value={stats?.volume ?? '—'} />
        <Stat label="Trades" value={stats ? String(stats.count) : '—'} />
      </div>
    </section>
  );
}

function Stat({ label, value, className = '' }: { label: string; value: string; className?: string }) {
  return (
    <div className="stat">
      <span className="stat-label">{label}</span>
      <span className={`stat-value num ${className}`}>{value}</span>
    </div>
  );
}
