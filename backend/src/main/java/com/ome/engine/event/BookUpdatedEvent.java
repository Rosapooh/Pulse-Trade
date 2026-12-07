package com.ome.engine.event;

import com.ome.engine.model.Side;

/**
 * Incremental L2 update: the new aggregate state of one price level.
 * {@code quantity == 0} means the level was removed.
 */
public record BookUpdatedEvent(
        String symbol,
        Side side,
        long price,
        long quantity,
        int orderCount,
        long timestamp
) implements EngineEvent {
}
