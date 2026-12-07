import { describe, expect, it } from 'vitest';
import { order, trade } from '../test/fakes';
import { chartGeometry, nearestPoint } from './chart';
import { add } from './decimal';
import { formatPercent, marketStats } from './marketStats';
import { newFills } from './orders';

describe('marketStats', () => {
  // newest first, as the API returns them: 100 → 110 → 95 → 105
  const trades = [trade(4, '105', '0.5'), trade(3, '95', '1'), trade(2, '110', '0.25', 'SELL'), trade(1, '100', '2')];

  it('summarises the window', () => {
    expect(marketStats(trades)).toEqual({
      last: '105', tick: 'up', change: '5', changePercent: 5,
      high: '110', low: '95', volume: '3.75', count: 4,
    });
  });

  it('reports the latest tick direction and negative change', () => {
    const s = marketStats([trade(2, '99.5', '1'), trade(1, '100', '1')])!;
    expect(s.tick).toBe('down');
    expect(s.change).toBe('-0.5');
    expect(formatPercent(s.changePercent)).toBe('-0.50%');
  });

  it('handles a single trade and an empty window', () => {
    expect(marketStats([trade(1, '100', '1')])).toMatchObject({ tick: 'flat', change: '0', changePercent: 0 });
    expect(marketStats([])).toBeNull();
    expect(formatPercent(1.234)).toBe('+1.23%');
  });

  it('adds volume exactly', () => {
    expect(add('0.1', '0.2')).toBe('0.3');
    expect(add('99.999', '0.001')).toBe('100');
  });
});

describe('chartGeometry', () => {
  it('places the oldest trade left, the newest right, higher prices higher', () => {
    const g = chartGeometry([trade(2, '110', '1'), trade(1, '100', '1')], 400, 200)!;
    const [oldest, newest] = g.points;
    expect(oldest.trade.tradeId).toBe(1);
    expect(newest.x).toBeGreaterThan(oldest.x);
    expect(newest.y).toBeLessThan(oldest.y); // SVG y grows downwards
    expect(g.lastY).toBe(newest.y);
    expect(g.line.startsWith('M')).toBe(true);
    expect(g.area.endsWith('Z')).toBe(true);
    expect(g.yTicks).toHaveLength(5);
    expect(g.yTicks[0].price).toBeGreaterThan(g.yTicks[4].price);
  });

  it('keeps a flat series inside the plot and handles a single point', () => {
    const g = chartGeometry([trade(2, '100', '1'), trade(1, '100', '1')], 400, 200)!;
    expect(g.min).toBeLessThan(100);
    expect(g.max).toBeGreaterThan(100);
    expect(g.points[0].y).toBeCloseTo(g.points[1].y);
    expect(chartGeometry([trade(1, '100', '1')], 400, 200)!.points).toHaveLength(1);
  });

  it('returns null without data or space, and finds the nearest point', () => {
    expect(chartGeometry([], 400, 200)).toBeNull();
    expect(chartGeometry([trade(1, '1', '1')], 0, 200)).toBeNull();
    const g = chartGeometry([trade(3, '3', '1'), trade(2, '2', '1'), trade(1, '1', '1')], 400, 200)!;
    expect(nearestPoint(g.points, g.points[2].x + 1)).toBe(2);
    expect(nearestPoint(g.points, -50)).toBe(0);
  });
});

describe('newFills', () => {
  it('reports only orders whose fills grew since last time', () => {
    const previous = new Map([[1, '0'], [2, '0.5'], [3, '1']]);
    const events = newFills(previous, [
      order({ orderId: 1, filledQuantity: '0.25' }),  // grew
      order({ orderId: 2, filledQuantity: '0.5' }),   // unchanged
      order({ orderId: 3, filledQuantity: '1' }),     // unchanged
      order({ orderId: 4, filledQuantity: '1' }),     // first time seen: not reported
    ]);
    expect(events).toHaveLength(1);
    expect(events[0].order.orderId).toBe(1);
    expect(events[0].filled).toBe('0.25');
  });
});
