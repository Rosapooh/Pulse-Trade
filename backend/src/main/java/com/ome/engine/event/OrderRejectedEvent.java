package com.ome.engine.event;

import com.ome.engine.model.RejectReason;

/** The order failed engine checks and never reached the book. */
public record OrderRejectedEvent(
        long orderId,
        String accountId,
        String symbol,
        RejectReason reason,
        long timestamp
) implements EngineEvent {
}
