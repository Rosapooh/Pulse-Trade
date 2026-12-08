// Mirrors the backend DTOs (com.ome.api.dto). Decimals are strings ("65000.25") end to end,
// so no precision is lost in JavaScript numbers.

export type Side = 'BUY' | 'SELL';
export type OrderType = 'LIMIT' | 'MARKET';
export type TimeInForce = 'GTC' | 'IOC' | 'FOK';
export type OrderStatus = 'NEW' | 'PARTIALLY_FILLED' | 'FILLED' | 'CANCELLED' | 'REJECTED';
export type CancelReason = 'USER_REQUESTED' | 'UNFILLED_REMAINDER' | 'FOK_NOT_FILLABLE';

/** A new guest account: the browser keeps username and password to sign in again later. */
export interface GuestResponse extends TokenResponse {
  username: string;
  password: string;
}

export interface TokenResponse {
  accessToken: string;
  tokenType: 'Bearer';
  expiresIn: number;
}

export interface Instrument {
  symbol: string;
  tickSize: string;
  lotSize: string;
  status: 'ACTIVE' | 'HALTED';
  maxOrderQuantity: string | null;
  maxOrderNotional: string | null;
  priceBandPercent: string | null;
}

export interface PriceLevel {
  price: string;
  quantity: string; // in a delta, "0" means the level was removed
  orderCount: number;
}

/** REST snapshot and WebSocket delta share this shape. */
export interface OrderBookMessage {
  symbol: string;
  sequence: number;
  bids: PriceLevel[];
  asks: PriceLevel[];
}

/** Real-world reference (index) price: the anchor for the price band and the market maker. */
export interface ReferencePrice {
  symbol: string;
  price: string;
  source: string; // "coinbase" (live) or "configured" (fallback)
  timestamp: string;
  stale: boolean;
}

export interface Balance {
  asset: string;
  total: string;
  available: string;
  /** Reserved by open orders. */
  held: string;
  priceUsd: string | null;
  valueUsd: string | null;
}

/** GET /api/account and /user/queue/account. */
export interface Account {
  account: string;
  balances: Balance[];
  totalValueUsd: string;
  startingValueUsd: string;
  /** Trading P&L: value now minus the starting balances valued at today's prices. */
  pnlUsd: string;
}

export interface Trade {
  tradeId: number; // unique per symbol
  symbol: string;
  price: string;
  quantity: string;
  takerSide: Side;
  timestamp: string;
}

export interface Order {
  orderId: number;
  symbol: string;
  side: Side;
  type: OrderType;
  timeInForce: TimeInForce;
  price: string | null;
  quantity: string;
  filledQuantity: string;
  remainingQuantity: string;
  averagePrice: string | null;
  status: OrderStatus;
  cancelReason: CancelReason | null;
  createdAt: string;
  updatedAt: string;
}

export interface PlaceOrderRequest {
  symbol: string;
  side: Side;
  type: OrderType;
  timeInForce?: TimeInForce;
  price?: string;
  quantity: string;
}

export interface PlaceOrderResponse {
  order: Order;
  trades: Trade[];
}

export interface FieldError {
  field: string;
  code: string;
  message: string;
}

export const OPEN_STATUSES: readonly OrderStatus[] = ['NEW', 'PARTIALLY_FILLED'];

export function isOpen(order: Pick<Order, 'status'>): boolean {
  return OPEN_STATUSES.includes(order.status);
}
