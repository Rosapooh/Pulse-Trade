package com.ome.engine.event;

import com.ome.engine.model.OrderStatus;

/** One side of a trade from a single order's point of view (emitted for both maker and taker). */
public record OrderFilledEvent(
        long orderId,
        String accountId,
        String symbol,
        long tradeId,
        long fillPrice,
        long fillQuantity,
        long remainingQuantity,
        OrderStatus status,
        boolean maker,
        long timestamp
) implements EngineEvent {
}
