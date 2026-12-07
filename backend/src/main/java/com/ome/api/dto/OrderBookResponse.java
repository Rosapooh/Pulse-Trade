package com.ome.api.dto;

import java.util.List;

/**
 * L2 order book. Used both for the REST snapshot and the /topic/orderbook.{symbol} deltas.
 *
 * <p>{@code sequence} increases with every command the symbol's engine processes. To keep a
 * live book: subscribe to deltas, fetch a snapshot, drop deltas with sequence &lt;= the
 * snapshot's, then apply the rest (replace each level; remove it when quantity is 0).
 *
 * @param bids best (highest) first
 * @param asks best (lowest) first
 */
public record OrderBookResponse(
        String symbol,
        long sequence,
        List<PriceLevelResponse> bids,
        List<PriceLevelResponse> asks
) {
}
