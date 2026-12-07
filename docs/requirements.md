# Requirements

## Functional (v1)
- **Order types:** LIMIT, MARKET
- **Time in force:** GTC (v1); IOC and FOK planned
- **Sides:** BUY, SELL
- **Matching rule:** price-time priority (best price first, then earliest order at that price)
- **Trade price:** the price of the resting (maker) order
- **Partial fills:** supported; the unfilled remainder of a LIMIT order rests on the book
- **MARKET orders:** match against available liquidity; any unfilled remainder is cancelled (never rests)
- **Cancel:** cancel any open order by ID
- **Instruments:** configurable symbols with tick size and lot size (e.g. BTC-USD, ETH-USD)
- **Market data:** live order book depth (L2) and trade feed over WebSocket
- **Queries:** order status, order book snapshot, recent trades

## Validation rules
- Quantity > 0 and a multiple of the lot size
- LIMIT price > 0 and a multiple of the tick size
- Symbol must exist and be active
- Risk checks: max order size, price band relative to last trade price

## Non-functional
| Concern     | Target                                                            |
|-------------|-------------------------------------------------------------------|
| Latency     | < 1 ms p99 for in-engine matching                                 |
| Throughput  | ≥ 50k orders/sec per symbol (engine only)                         |
| Determinism | Same input sequence always produces the same trades               |
| Recovery    | Order book rebuilt from snapshot + event journal after restart    |
| Precision   | Prices and quantities held as `long` ticks/lots, never `double`   |
