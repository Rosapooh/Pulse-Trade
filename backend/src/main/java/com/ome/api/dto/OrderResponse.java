package com.ome.api.dto;

import com.ome.engine.model.CancelReason;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * An order's current state. Also the payload of private WebSocket updates (/user/queue/orders).
 *
 * @param price             null for MARKET orders
 * @param remainingQuantity quantity still working on the book; 0 once the order is closed
 * @param averagePrice      volume-weighted fill price; null until the first fill
 * @param cancelReason      set only when status is CANCELLED
 */
public record OrderResponse(
        long orderId,
        String symbol,
        Side side,
        OrderType type,
        TimeInForce timeInForce,
        BigDecimal price,
        BigDecimal quantity,
        BigDecimal filledQuantity,
        BigDecimal remainingQuantity,
        BigDecimal averagePrice,
        OrderStatus status,
        CancelReason cancelReason,
        Instant createdAt,
        Instant updatedAt
) {
}
