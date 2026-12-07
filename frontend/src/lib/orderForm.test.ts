import { describe, expect, it } from 'vitest';
import { BTC } from '../test/fakes';
import { estimatedValue, hasErrors, priceBand, toRequest, validateOrderForm, type OrderFormValues } from './orderForm';

const limit = (price: string, quantity: string): OrderFormValues =>
  ({ side: 'BUY', type: 'LIMIT', timeInForce: 'GTC', price, quantity });

describe('validateOrderForm', () => {
  it('accepts a valid limit order', () => {
    expect(validateOrderForm(limit('65000.25', '0.5'), BTC)).toEqual({});
  });

  it('requires price and quantity for limit orders', () => {
    expect(validateOrderForm(limit('', ''), BTC)).toEqual({
      price: 'Price is required',
      quantity: 'Quantity is required',
    });
  });

  it('enforces tick and lot size exactly', () => {
    expect(validateOrderForm(limit('65000.255', '0.00015'), BTC)).toEqual({
      price: 'Must be a multiple of 0.01',
      quantity: 'Must be a multiple of 0.0001',
    });
  });

  it('rejects non-numbers, negatives and zero', () => {
    for (const bad of ['abc', '-1', '0', '1e3']) {
      expect(validateOrderForm(limit(bad, bad), BTC)).toMatchObject({
        price: 'Enter a positive number', quantity: 'Enter a positive number',
      });
    }
  });

  it('mirrors the server risk limits for quantity and order value', () => {
    expect(validateOrderForm(limit('100', '100.0001'), BTC).quantity).toBe('Maximum is 100');
    expect(validateOrderForm(limit('60000', '90'), BTC).quantity).toBe('Order value exceeds 5000000');
    expect(validateOrderForm(limit('50000', '100'), BTC)).toEqual({}); // exactly at both limits
  });

  it('market orders need no price and cannot be GTC', () => {
    const market: OrderFormValues = { side: 'SELL', type: 'MARKET', timeInForce: 'IOC', price: 'ignored', quantity: '1' };
    expect(validateOrderForm(market, BTC)).toEqual({});
    expect(validateOrderForm({ ...market, timeInForce: 'GTC' }, BTC)).toEqual({
      timeInForce: 'GTC is not allowed for MARKET orders',
    });
  });

  it('hasErrors reflects the result', () => {
    expect(hasErrors({})).toBe(false);
    expect(hasErrors({ price: 'x' })).toBe(true);
  });
});

describe('toRequest / estimatedValue', () => {
  it('sends trimmed strings and omits price for market orders', () => {
    expect(toRequest(limit(' 50000 ', ' 0.5 '), 'BTC-USD')).toEqual({
      symbol: 'BTC-USD', side: 'BUY', type: 'LIMIT', timeInForce: 'GTC', price: '50000', quantity: '0.5',
    });
    expect(toRequest({ ...limit('50000', '1'), type: 'MARKET', timeInForce: 'IOC' }, 'BTC-USD').price).toBeUndefined();
  });

  it('estimates value exactly for complete limit orders only', () => {
    expect(estimatedValue(limit('65000.25', '0.5'))).toBe('32500.125');
    expect(estimatedValue(limit('65000.25', ''))).toBeNull();
    expect(estimatedValue({ ...limit('1', '1'), type: 'MARKET' })).toBeNull();
  });
});

describe('price band (mirrors the server risk check)', () => {
  // ±10% around a reference of 78 allows 70.2 – 85.8 (the case that once locked BTC near $78).
  it('computes the allowed range around the last trade', () => {
    expect(priceBand(BTC, '78')).toEqual({ low: '70.2', high: '85.8', reference: '78', percent: '10' });
    expect(priceBand(BTC, null)).toBeNull();                              // nothing traded yet: no band
    expect(priceBand({ ...BTC, priceBandPercent: null }, '78')).toBeNull(); // no band configured
  });

  it('accepts prices on the edges and rejects anything outside with a clear message', () => {
    expect(validateOrderForm(limit('70.2', '1'), BTC, '78')).toEqual({});
    expect(validateOrderForm(limit('85.8', '1'), BTC, '78')).toEqual({});
    expect(validateOrderForm(limit('85.81', '1'), BTC, '78').price)
      .toBe('Must be between 70.2 and 85.8 (±10% of the index price 78)');
    expect(validateOrderForm(limit('50000', '1'), BTC, '78').price).toContain('between 70.2 and 85.8');
  });

  it('does not apply to market orders or before the first trade', () => {
    const market: OrderFormValues = { side: 'BUY', type: 'MARKET', timeInForce: 'IOC', price: '', quantity: '1' };
    expect(validateOrderForm(market, BTC, '78')).toEqual({});
    expect(validateOrderForm(limit('50000', '1'), BTC, undefined)).toEqual({});
  });
});
