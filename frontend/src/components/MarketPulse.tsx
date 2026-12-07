import { useEffect, useState } from 'react';
import type { Trade } from '../api/types';
import { marketPulse, MOOD_LABELS } from '../lib/marketPulse';
import { PulseLine } from './Icons';

/**
 * Pulse Trade's signature panel: market activity as a heartbeat (trades per minute) and the
 * balance between aggressive buyers and sellers.
 */
export function MarketPulse({ trades }: { trades: Trade[] }) {
  const now = useNow(1000);
  const pulse = marketPulse(trades, now);
  const buy = pulse.buyPercent;

  return (
    <section className="panel market-pulse" aria-label="Market pulse">
      <div className="panel-header">
        <h2>Market pulse</h2>
        <span className={`mood mood-${pulse.mood}`}>{MOOD_LABELS[pulse.mood]}</span>
      </div>
      <div className="pulse-body">
        <div className={`heart mood-${pulse.mood}`} style={{ ['--beat' as string]: `${pulse.beatSeconds}s` }}>
          <PulseLine className="heart-line" />
        </div>
        <div className="bpm" aria-label="Trades per minute">
          <span className="num bpm-value">{pulse.bpm}</span>
          <span className="bpm-unit">BPM<small>trades / min</small></span>
        </div>
      </div>
      <div className="pressure" aria-label="Buy and sell pressure">
        <div className="pressure-bar" role="img"
             aria-label={buy === null ? 'No recent trades' : `Buyers ${buy}%, sellers ${100 - buy}%`}>
          <span className="pressure-buy" style={{ width: `${buy ?? 50}%` }} />
          <span className="pressure-sell" style={{ width: `${buy === null ? 50 : 100 - buy}%` }} />
        </div>
        <div className="pressure-labels small">
          <span className="buy">Buyers {buy === null ? '—' : `${buy}%`}</span>
          <span className="sell">Sellers {buy === null ? '—' : `${100 - buy}%`}</span>
        </div>
      </div>
    </section>
  );
}

/** Re-renders every `intervalMs` so time-windowed readings (BPM) stay current. */
function useNow(intervalMs: number): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), intervalMs);
    return () => clearInterval(timer);
  }, [intervalMs]);
  return now;
}
