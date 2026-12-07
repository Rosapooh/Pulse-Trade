package com.ome.store;

import com.ome.engine.model.CancelReason;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;

/**
 * Immutable snapshot of an order's current state, in engine units (ticks/lots).
 * A new instance replaces the old one on every change, so readers never see a half-update.
 *
 * @param filledValue sum of (fill price ticks × fill lots), used for the average fill price
 */
public record OrderView(
        long orderId,
        String accountId,
        String symbol,
        Side side,
        OrderType type,
        TimeInForce timeInForce,
        long price,
        long quantity,
        long filledQuantity,
        long filledValue,
        OrderStatus status,
        CancelReason cancelReason,
        long createdAt,
        long updatedAt
) {
    public long remainingQuantity() {
        return status.isTerminal() ? 0 : quantity - filledQuantity;
    }

    OrderView withFill(long price, long qty, OrderStatus newStatus, long timestamp) {
        return new OrderView(orderId, accountId, symbol, side, type, timeInForce, this.price, quantity,
                filledQuantity + qty, Math.addExact(filledValue, Math.multiplyExact(price, qty)),
                newStatus, cancelReason, createdAt, timestamp);
    }

    OrderView withCancel(CancelReason reason, long timestamp) {
        return new OrderView(orderId, accountId, symbol, side, type, timeInForce, price, quantity,
                filledQuantity, filledValue, OrderStatus.CANCELLED, reason, createdAt, timestamp);
    }
}
