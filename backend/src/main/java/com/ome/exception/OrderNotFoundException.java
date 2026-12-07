package com.ome.exception;

/**
 * The order does not exist <b>or belongs to another account</b>. Both cases look the same to
 * the caller, so order ids of other users cannot be probed.
 */
public class OrderNotFoundException extends RuntimeException {

    public OrderNotFoundException(long orderId) {
        super("Order " + orderId + " not found");
    }
}
