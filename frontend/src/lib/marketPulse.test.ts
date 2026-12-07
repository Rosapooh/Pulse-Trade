import { describe, expect, it } from 'vitest';
import type { Trade } from '../api/types';
import { marketPulse } from './marketPulse';

const NOW = Date.parse('2026-12-07T10:00:00Z');

function at(secondsAgo: number, quantity: string, side: 'BUY' | 'SELL', id = secondsAgo): Trade {
  return { tradeId: id, symbol: 'BTC-USD', price: '47900', quantity, takerSide: side,
    timestamp: new Date(NOW - secondsAgo * 1000).toISOString() };
}

describe('marketPulse', () => {
  it('counts trades in the last minute as BPM and reads buy pressure from volume', () => {
    const trades = [at(5, '3', 'BUY', 4), at(20, '1', 'SELL', 3), at(59, '1', 'BUY', 2), at(90, '5', 'SELL', 1)];

    const pulse = marketPulse(trades, NOW);

    expect(pulse.bpm).toBe(3);             // the 90 s old trade is outside the minute
    expect(pulse.buyPercent).toBe(40);     // buys 4 of 10 volume (pressure uses recent trades, not just the minute)
    expect(pulse.mood).toBe('calm');
  });

  it('is flat with no recent trades, and has no pressure reading without trades', () => {
    expect(marketPulse([at(300, '1', 'BUY')], NOW)).toMatchObject({ bpm: 0, mood: 'flat', beatSeconds: 2.4, buyPercent: 100 });
    expect(marketPulse([], NOW)).toMatchObject({ bpm: 0, mood: 'flat', buyPercent: null });
  });

  it('beats faster as activity rises, within readable limits', () => {
    const burst = (n: number) => Array.from({ length: n }, (_, i) => at(i % 50, '1', i % 2 ? 'BUY' : 'SELL', i));

    expect(marketPulse(burst(30), NOW)).toMatchObject({ bpm: 30, mood: 'active', beatSeconds: 2 });
    expect(marketPulse(burst(120), NOW)).toMatchObject({ bpm: 120, mood: 'racing', beatSeconds: 0.5 });
    expect(marketPulse(burst(1000), NOW).beatSeconds).toBe(0.35); // clamped
  });

  it('limits pressure to the most recent trades', () => {
    const trades = [at(1, '1', 'SELL', 3), at(2, '1', 'SELL', 2), at(3, '100', 'BUY', 1)];
    expect(marketPulse(trades, NOW, 2).buyPercent).toBe(0); // only the 2 newest count
  });
});
