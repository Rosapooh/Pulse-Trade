import type { Trade } from '../api/types';

export type PulseMood = 'flat' | 'calm' | 'active' | 'racing';

export interface MarketPulse {
  /** Trades in the last minute: the market's "heart rate". */
  bpm: number;
  mood: PulseMood;
  /** Share of recent volume where the buyer was the aggressor (0–100), or null without trades. */
  buyPercent: number | null;
  /** Seconds per heartbeat for the animation: faster market → faster beat. */
  beatSeconds: number;
}

/**
 * Pulse Trade's signature reading of market activity:
 * - **BPM**: trades in the last 60 s.
 * - **Pressure**: taker-buy volume share over the most recent trades (who is pushing the price).
 * Numbers are for display only.
 *
 * @param newestFirst recent trades, as the API returns them
 */
export function marketPulse(newestFirst: Trade[], now: number, pressureWindow = 50): MarketPulse {
  const minuteAgo = now - 60_000;
  const bpm = newestFirst.filter((t) => Date.parse(t.timestamp) > minuteAgo).length;

  let buy = 0;
  let total = 0;
  for (const t of newestFirst.slice(0, pressureWindow)) {
    const qty = Number(t.quantity);
    total += qty;
    if (t.takerSide === 'BUY') buy += qty;
  }

  const mood: PulseMood = bpm === 0 ? 'flat' : bpm < 10 ? 'calm' : bpm < 60 ? 'active' : 'racing';
  // 60 BPM → one beat per second, clamped so the animation stays readable.
  const beatSeconds = bpm === 0 ? 2.4 : Math.min(2.4, Math.max(0.35, 60 / bpm));
  return { bpm, mood, buyPercent: total > 0 ? Math.round((buy / total) * 100) : null, beatSeconds };
}

export const MOOD_LABELS: Record<PulseMood, string> = {
  flat: 'Quiet',
  calm: 'Calm',
  active: 'Active',
  racing: 'Racing',
};
