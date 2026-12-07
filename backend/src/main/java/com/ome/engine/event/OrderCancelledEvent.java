package com.ome.engine.event;

import com.ome.engine.model.CancelReason;

public record OrderCancelledEvent(
        long orderId,
        String accountId,
        String symbol,
        long cancelledQuantity,
        CancelReason reason,
        long timestamp
) implements EngineEvent {
}
