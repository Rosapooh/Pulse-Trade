import { compareDecimal } from './decimal';

export type AlertKind = 'price-above' | 'price-below' | 'move' | 'bpm';

/** A Pulse Alert: a rule watched in the browser, fired once, then re-armable. */
export interface PulseAlert {
  id: string;
  symbol: string;
  kind: AlertKind;
  /** Price (for price alerts), percent (for move alerts) or trades per minute (for BPM alerts). */
  value: string;
  /** Look-back window for move alerts, in minutes. */
  windowMinutes?: number;
  createdAt: number;
  triggeredAt: number | null;
  /**
   * Set when re-armed while the condition may still be true: the alert first waits for the
   * condition to become false, so it fires on the next crossing instead of immediately again.
   */
  waitForReset?: boolean;
}

export interface PricePoint {
  t: number;
  price: string;
}

export interface AlertContext {
  now: number;
  /** Live index price of the alert's symbol. */
  price: string | null;
  /** Recent index prices of the alert's symbol, oldest first. */
  history: PricePoint[];
  /** Trades per minute; null when this symbol's trades aren't loaded (BPM alerts then wait). */
  bpm: number | null;
}

export interface AlertCheck {
  triggered: boolean;
  message?: string;
}

/** Whether an (armed) alert's condition holds right now. */
export function checkAlert(alert: PulseAlert, ctx: AlertContext): AlertCheck {
  const { symbol, kind, value } = alert;
  switch (kind) {
    case 'price-above':
      return ctx.price !== null && compareDecimal(ctx.price, value) >= 0
        ? { triggered: true, message: `${symbol} is above ${value} (now ${ctx.price})` }
        : { triggered: false };
    case 'price-below':
      return ctx.price !== null && compareDecimal(ctx.price, value) <= 0
        ? { triggered: true, message: `${symbol} is below ${value} (now ${ctx.price})` }
        : { triggered: false };
    case 'move': {
      const windowMs = (alert.windowMinutes ?? 5) * 60_000;
      const start = ctx.history.find((p) => p.t >= ctx.now - windowMs);
      if (ctx.price === null || !start || Number(start.price) === 0) {
        return { triggered: false };
      }
      const change = ((Number(ctx.price) - Number(start.price)) / Number(start.price)) * 100;
      return Math.abs(change) >= Number(value)
        ? { triggered: true, message: `${symbol} moved ${change > 0 ? '+' : ''}${change.toFixed(2)}% in ${alert.windowMinutes ?? 5} min` }
        : { triggered: false };
    }
    case 'bpm':
      return ctx.bpm !== null && ctx.bpm >= Number(value)
        ? { triggered: true, message: `${symbol} heartbeat hit ${ctx.bpm} BPM` }
        : { triggered: false };
  }
}

export function describeAlert(alert: PulseAlert): string {
  switch (alert.kind) {
    case 'price-above': return `Price ≥ ${alert.value}`;
    case 'price-below': return `Price ≤ ${alert.value}`;
    case 'move': return `Moves ±${alert.value}% in ${alert.windowMinutes ?? 5} min`;
    case 'bpm': return `Heartbeat ≥ ${alert.value} BPM`;
  }
}

/** Drops price points older than `keepMs` (the longest move window we support). */
export function trimHistory(history: PricePoint[], now: number, keepMs = 60 * 60_000): PricePoint[] {
  const cutoff = now - keepMs;
  const i = history.findIndex((p) => p.t >= cutoff);
  return i <= 0 ? history : history.slice(i);
}
