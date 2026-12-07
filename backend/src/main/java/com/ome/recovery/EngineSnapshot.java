package com.ome.recovery;

import com.ome.engine.model.Order;
import com.ome.store.OrderView;

import java.util.List;

/**
 * Point-in-time state of one symbol's engine, enough to resume without replaying older commands.
 *
 * @param sequence       last command included; replay resumes at sequence + 1
 * @param lastTradeId    per-symbol trade id counter
 * @param lastTradePrice in ticks, or null if nothing has traded
 * @param restingOrders  open orders in book priority order (bids best-first, asks best-first, FIFO)
 */
public record EngineSnapshot(
        String symbol,
        long sequence,
        long lastTradeId,
        Long lastTradePrice,
        List<OrderView> restingOrders
) {
    public EngineSnapshot {
        restingOrders = List.copyOf(restingOrders);
    }

    /** Engine orders to load into the book, preserving priority order. */
    public List<Order> toEngineOrders() {
        return restingOrders.stream()
                .map(v -> Order.restore(v.orderId(), v.accountId(), v.symbol(), v.side(), v.type(), v.timeInForce(),
                        v.price(), v.quantity(), v.quantity() - v.filledQuantity(), v.createdAt()))
                .toList();
    }
}
