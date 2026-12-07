import { describe, expect, it } from 'vitest';
import { checkAlert, describeAlert, trimHistory, type AlertContext, type PulseAlert } from './alerts';
import { floorDiv } from './decimal';
import { depthGeometry } from './depth';

const alert = (patch: Partial<PulseAlert>): PulseAlert =>
  ({ id: '1', symbol: 'BTC-USD', kind: 'price-above', value: '50000', createdAt: 0, triggeredAt: null, ...patch });

const NOW = 1_800_000_000_000;
const ctx = (patch: Partial<AlertContext>): AlertContext => ({ now: NOW, price: null, history: [], bpm: null, ...patch });

describe('Pulse Alerts', () => {
  it('fires price alerts at or beyond the level', () => {
    expect(checkAlert(alert({ kind: 'price-above', value: '50000' }), ctx({ price: '49999.99' })).triggered).toBe(false);
    expect(checkAlert(alert({ kind: 'price-above', value: '50000' }), ctx({ price: '50000' }))).toEqual(
      { triggered: true, message: 'BTC-USD is above 50000 (now 50000)' });
    expect(checkAlert(alert({ kind: 'price-below', value: '45000' }), ctx({ price: '44999' })).triggered).toBe(true);
    expect(checkAlert(alert({ kind: 'price-below', value: '45000' }), ctx({ price: null })).triggered).toBe(false);
  });

  it('fires move alerts on a big enough change within the window, either direction', () => {
    const history = [
      { t: NOW - 10 * 60_000, price: '40000' },   // outside a 5-minute window: ignored
      { t: NOW - 4 * 60_000, price: '50000' },    // the window's starting price
      { t: NOW - 1 * 60_000, price: '50200' },
    ];
    const move = alert({ kind: 'move', value: '1', windowMinutes: 5 });

    expect(checkAlert(move, ctx({ price: '50400', history })).triggered).toBe(false);   // +0.8%
    expect(checkAlert(move, ctx({ price: '50500', history })).message).toBe('BTC-USD moved +1.00% in 5 min');
    expect(checkAlert(move, ctx({ price: '49400', history })).message).toBe('BTC-USD moved -1.20% in 5 min');
    expect(checkAlert(move, ctx({ price: '50500', history: [] })).triggered).toBe(false); // no history yet
  });

  it('fires heartbeat alerts only when the symbol\'s trades are known', () => {
    const bpm = alert({ kind: 'bpm', value: '30' });
    expect(checkAlert(bpm, ctx({ bpm: 29 })).triggered).toBe(false);
    expect(checkAlert(bpm, ctx({ bpm: 30 })).message).toBe('BTC-USD heartbeat hit 30 BPM');
    expect(checkAlert(bpm, ctx({ bpm: null })).triggered).toBe(false);
  });

  it('describes alerts and trims old price history', () => {
    expect(describeAlert(alert({ kind: 'move', value: '2', windowMinutes: 15 }))).toBe('Moves ±2% in 15 min');
    expect(describeAlert(alert({ kind: 'bpm', value: '60' }))).toBe('Heartbeat ≥ 60 BPM');
    const h = [{ t: NOW - 2 * 3_600_000, price: '1' }, { t: NOW - 60_000, price: '2' }];
    expect(trimHistory(h, NOW)).toEqual([{ t: NOW - 60_000, price: '2' }]);
  });
});

describe('floorDiv (max affordable quantity)', () => {
  it('never rounds up past what the balance can pay for', () => {
    expect(floorDiv('1000', '47000', '0.0001')).toBe('0.0212');   // 0.021276… → 0.0212
    expect(floorDiv('100000', '50000', '0.0001')).toBe('2');
    expect(floorDiv('0.37', '1', '0.001')).toBe('0.37');
    expect(floorDiv('1', '3', '0.25')).toBe('0.25');
    expect(() => floorDiv('1', '0', '0.01')).toThrow();
  });
});

describe('depthGeometry', () => {
  const level = (price: string, quantity: string) => ({ price, quantity, orderCount: 1 });

  it('places bids left and asks right of the mid, with depth growing away from the spread', () => {
    const g = depthGeometry([level('99', '1'), level('98', '2')], [level('101', '1'), level('102', '3')], 400, 200)!;
    const bids = g.levels.filter((l) => l.side === 'bid');
    const asks = g.levels.filter((l) => l.side === 'ask');

    expect(bids.map((l) => l.total)).toEqual([1, 3]);
    expect(asks.map((l) => l.total)).toEqual([1, 4]);
    expect(g.maxTotal).toBe(4);
    expect(Math.max(...bids.map((l) => l.x))).toBeLessThan(g.midX!);
    expect(Math.min(...asks.map((l) => l.x))).toBeGreaterThan(g.midX!);
    expect(asks[1].y).toBeLessThan(asks[0].y); // deeper = taller (SVG y grows down)
    expect(g.bidArea.endsWith('Z')).toBe(true);
    expect(g.askArea.startsWith('M')).toBe(true);
  });

  it('handles one-sided and empty books', () => {
    const oneSided = depthGeometry([level('99', '1')], [], 400, 200)!;
    expect(oneSided.askArea).toBe('');
    expect(oneSided.midX).toBeNull();
    expect(depthGeometry([], [], 400, 200)).toBeNull();
  });
});
