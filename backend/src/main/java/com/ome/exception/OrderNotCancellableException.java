package com.ome.exception;

import com.ome.engine.model.OrderStatus;

/** The order exists but is already closed (filled, cancelled or rejected). */
public class OrderNotCancellableException extends RuntimeException {

    private final OrderStatus status;

    public OrderNotCancellableException(long orderId, OrderStatus status) {
        super("Order " + orderId + " cannot be cancelled: it is " + status);
        this.status = status;
    }

    public OrderStatus status() {
        return status;
    }
}
