package com.ome.engine.event;

import com.ome.engine.model.RejectReason;

/** A cancel request could not be applied (e.g. the order is unknown or already completed). */
public record CancelRejectedEvent(
        long orderId,
        String symbol,
        RejectReason reason,
        long timestamp
) implements EngineEvent {
}
