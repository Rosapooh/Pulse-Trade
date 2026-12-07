import type { Instrument, OrderType, PlaceOrderRequest, Side, TimeInForce } from '../api/types';
import {
  add, compareDecimal, floorDiv, isDecimal, isMultipleOf, isPositive, multiply, roundDownToMultiple, roundUpToMultiple,
  subtract,
} from './decimal';

export interface OrderFormValues {
  side: Side;
  type: OrderType;
  timeInForce: TimeInForce;
  price: string;
  quantity: string;
}

export type OrderFormErrors = Partial<Record<'price' | 'quantity' | 'timeInForce', string>>;

/** Time-in-force choices per type: a MARKET order can never rest, so GTC is not offered. */
export const TIME_IN_FORCE: Record<OrderType, TimeInForce[]> = {
  LIMIT: ['GTC', 'IOC', 'FOK'],
  MARKET: ['IOC', 'FOK'],
};

export interface PriceBand {
  low: string;
  high: string;
  reference: string;
  percent: string;
}

/**
 * The prices the server's risk check accepts for a limit order: ±priceBandPercent around the
 * reference (index) price, inclusive, with both edges rounded inwards to the tick grid so they are
 * prices a user can actually enter. Null without a band or a reference price.
 */
export function priceBand(instrument: Instrument, referencePrice: string | null | undefined): PriceBand | null {
  if (!instrument.priceBandPercent || !referencePrice) {
    return null;
  }
  const width = multiply(multiply(referencePrice, instrument.priceBandPercent), '0.01');
  return {
    low: roundUpToMultiple(subtract(referencePrice, width), instrument.tickSize),
    high: roundDownToMultiple(add(referencePrice, width), instrument.tickSize),
    reference: referencePrice, percent: instrument.priceBandPercent };
}

/**
 * Client-side checks mirroring the server's OrderValidator and RiskChecker (max quantity, max
 * notional, price band), so mistakes are caught before a round trip. The server stays authoritative.
 *
 * @param referencePrice the instrument's reference (index) price, for the price band check
 * @param available      the user's available base/quote balances (balance minus open-order holds)
 */
export function validateOrderForm(values: OrderFormValues, instrument: Instrument,
                                  referencePrice?: string | null, available?: Available | null): OrderFormErrors {
  const errors: OrderFormErrors = {};
  const qty = values.quantity.trim();
  const price = values.price.trim();

  if (!qty) {
    errors.quantity = 'Quantity is required';
  } else if (!isDecimal(qty) || !isPositive(qty)) {
    errors.quantity = 'Enter a positive number';
  } else if (!isMultipleOf(qty, instrument.lotSize)) {
    errors.quantity = `Must be a multiple of ${instrument.lotSize}`;
  } else if (instrument.maxOrderQuantity && compareDecimal(qty, instrument.maxOrderQuantity) > 0) {
    errors.quantity = `Maximum is ${instrument.maxOrderQuantity}`;
  }

  if (values.type === 'LIMIT') {
    if (!price) {
      errors.price = 'Price is required';
    } else if (!isDecimal(price) || !isPositive(price)) {
      errors.price = 'Enter a positive number';
    } else if (!isMultipleOf(price, instrument.tickSize)) {
      errors.price = `Must be a multiple of ${instrument.tickSize}`;
    } else if (outsideBand(price, priceBand(instrument, referencePrice))) {
      const band = priceBand(instrument, referencePrice)!;
      errors.price = `Must be between ${band.low} and ${band.high} (±${band.percent}% of the index price ${band.reference})`;
    }
    if (!errors.price && !errors.quantity && instrument.maxOrderNotional
        && compareDecimal(multiply(price, qty), instrument.maxOrderNotional) > 0) {
      errors.quantity = `Order value exceeds ${instrument.maxOrderNotional}`;
    }
  }

  if (available && !errors.quantity && !errors.price) {
    const [base, quote] = instrument.symbol.split('-');
    if (values.side === 'SELL' && compareDecimal(qty, available.base) > 0) {
      errors.quantity = `Insufficient ${base}: available ${available.base}`;
    } else if (values.side === 'BUY' && values.type === 'LIMIT' && compareDecimal(multiply(price, qty), available.quote) > 0) {
      errors.quantity = `Insufficient ${quote}: available ${available.quote}, needs ${multiply(price, qty)}`;
    }
  }

  if (!TIME_IN_FORCE[values.type].includes(values.timeInForce)) {
    errors.timeInForce = `${values.timeInForce} is not allowed for ${values.type} orders`;
  }
  return errors;
}

export function hasErrors(errors: OrderFormErrors): boolean {
  return Object.keys(errors).length > 0;
}

export function toRequest(values: OrderFormValues, symbol: string): PlaceOrderRequest {
  return {
    symbol,
    side: values.side,
    type: values.type,
    timeInForce: values.timeInForce,
    price: values.type === 'LIMIT' ? values.price.trim() : undefined,
    quantity: values.quantity.trim(),
  };
}

/** price × quantity for display, or null while either input is incomplete. */
export function estimatedValue(values: OrderFormValues): string | null {
  const price = values.price.trim();
  const qty = values.quantity.trim();
  if (values.type !== 'LIMIT' || !isDecimal(price) || !isDecimal(qty)) {
    return null;
  }
  return multiply(price, qty);
}

function outsideBand(price: string, band: PriceBand | null): boolean {
  return band !== null && (compareDecimal(price, band.low) < 0 || compareDecimal(price, band.high) > 0);
}

/** Available balances for the instrument's two assets. */
export interface Available {
  base: string;
  quote: string;
}

/**
 * Quantity for a "25% / 50% / 75% / Max" button, rounded DOWN to the lot size so it is always
 * affordable. Buys spend that share of the available quote at the entered price (or the index
 * price for market orders); sells offer that share of the available base. Null if it can't be
 * worked out yet (e.g. a buy without any price).
 */
export function quantityForShare(percent: number, side: 'BUY' | 'SELL', available: Available, instrument: Instrument,
                                 price: string | null): string | null {
  const share = multiply(side === 'BUY' ? available.quote : available.base, String(percent / 100));
  if (side === 'SELL') {
    return floorDiv(share, '1', instrument.lotSize);
  }
  if (!price || !isDecimal(price) || !isPositive(price)) {
    return null;
  }
  return floorDiv(share, price, instrument.lotSize);
}
