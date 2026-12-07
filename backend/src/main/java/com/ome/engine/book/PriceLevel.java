package com.ome.engine.book;

import com.ome.engine.model.Order;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;

/**
 * All resting orders at a single price, in time priority (FIFO).
 *
 * <p>Backed by a {@link LinkedHashMap} keyed by order id: insertion order gives FIFO,
 * and removal by id (cancel) is O(1).
 */
public final class PriceLevel {

    private final long price;
    private final LinkedHashMap<Long, Order> orders = new LinkedHashMap<>();
    private long totalQuantity;

    public PriceLevel(long price) {
        this.price = price;
    }

    void add(Order order) {
        if (order.price() != price) {
            throw new IllegalArgumentException("Order price " + order.price() + " != level price " + price);
        }
        if (orders.putIfAbsent(order.orderId(), order) != null) {
            throw new IllegalArgumentException("Order " + order.orderId() + " already at level " + price);
        }
        totalQuantity += order.remainingQuantity();
    }

    /** Removes the order and subtracts its remaining quantity. */
    boolean remove(Order order) {
        if (orders.remove(order.orderId()) == null) {
            return false;
        }
        totalQuantity -= order.remainingQuantity();
        return true;
    }

    /** Must be called after a resting order at this level has been filled by {@code qty}. */
    void onFill(Order order, long qty) {
        totalQuantity -= qty;
        if (order.remainingQuantity() == 0) {
            orders.remove(order.orderId());
        }
    }

    /** The oldest order at this level (next to match), or {@code null} if empty. */
    public Order head() {
        return orders.isEmpty() ? null : orders.firstEntry().getValue();
    }

    public long price() {
        return price;
    }

    public long totalQuantity() {
        return totalQuantity;
    }

    public int orderCount() {
        return orders.size();
    }

    public boolean isEmpty() {
        return orders.isEmpty();
    }

    /** Orders in time priority. Read-only view. */
    public Collection<Order> orders() {
        return Collections.unmodifiableCollection(orders.values());
    }

    @Override
    public String toString() {
        return "PriceLevel{price=" + price + ", qty=" + totalQuantity + ", orders=" + orders.size() + '}';
    }
}
