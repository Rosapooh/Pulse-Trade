import { describe, expect, it } from 'vitest';
import { order, trade } from '../test/fakes';
import { mergeTrades, upsertOrder, upsertOrders } from './orders';

describe('upsertOrder', () => {
  it('inserts newest order first', () => {
    const list = upsertOrders([], [order({ orderId: 1 }), order({ orderId: 3 }), order({ orderId: 2 })]);
    expect(list.map((o) => o.orderId)).toEqual([3, 2, 1]);
  });

  it('replaces with a newer version', () => {
    const v1 = order({ orderId: 1, updatedAt: '2026-12-06T10:00:00Z' });
    const v2 = order({ orderId: 1, status: 'FILLED', filledQuantity: '1', updatedAt: '2026-12-06T10:00:01Z' });
    expect(upsertOrder([v1], v2)).toEqual([v2]);
  });

  it('never lets a stale version overwrite a newer one (REST vs WebSocket race)', () => {
    const newer = order({ orderId: 1, status: 'FILLED', filledQuantity: '1', updatedAt: '2026-12-06T10:00:01Z' });
    const stale = order({ orderId: 1, status: 'NEW', updatedAt: '2026-12-06T10:00:00Z' });
    const list = [newer];
    expect(upsertOrder(list, stale)).toBe(list);
  });

  it('on equal timestamps prefers more fills or a closed state', () => {
    const t = '2026-12-06T10:00:00Z';
    const partial = order({ orderId: 1, status: 'PARTIALLY_FILLED', filledQuantity: '0.5', updatedAt: t });
    const fresh = order({ orderId: 1, status: 'NEW', filledQuantity: '0', updatedAt: t });
    const cancelled = order({ orderId: 1, status: 'CANCELLED', filledQuantity: '0', updatedAt: t });

    expect(upsertOrder([partial], fresh)[0].status).toBe('PARTIALLY_FILLED');
    expect(upsertOrder([fresh], partial)[0].status).toBe('PARTIALLY_FILLED');
    expect(upsertOrder([fresh], cancelled)[0].status).toBe('CANCELLED');
  });
});

describe('mergeTrades', () => {
  it('deduplicates by tradeId, newest first, with a limit', () => {
    const merged = mergeTrades([trade(1, '100', '1'), trade(2, '101', '1')], [trade(2, '101', '1'), trade(3, '102', '1')], 2);
    expect(merged.map((t) => t.tradeId)).toEqual([3, 2]);
  });
});
