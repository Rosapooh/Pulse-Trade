package com.ome.engine.model;

import java.util.Objects;

/**
 * A live order owned by the matching engine.
 *
 * <p>Prices are expressed in <b>ticks</b> and quantities in <b>lots</b> (both {@code long}),
 * never floating point. Conversion to/from decimal happens at the API edge.
 *
 * <p>This class is mutable and <b>not thread-safe</b>: only the engine thread for the order's
 * symbol may modify it. Anything leaving the engine is published as immutable events.
 */
public final class Order {

    private final long orderId;
    private final String accountId;
    private final String symbol;
    private final Side side;
    private final OrderType type;
    private final TimeInForce timeInForce;
    private final long price;
    private final long quantity;
    private final long timestamp;

    private long remainingQuantity;
    private OrderStatus status;

    private Order(long orderId, String accountId, String symbol, Side side, OrderType type,
                  TimeInForce timeInForce, long price, long quantity, long timestamp) {
        this.orderId = orderId;
        this.accountId = Objects.requireNonNull(accountId, "accountId");
        this.symbol = Objects.requireNonNull(symbol, "symbol");
        this.side = Objects.requireNonNull(side, "side");
        this.type = Objects.requireNonNull(type, "type");
        this.timeInForce = Objects.requireNonNull(timeInForce, "timeInForce");
        this.price = price;
        this.quantity = quantity;
        this.timestamp = timestamp;
        this.remainingQuantity = quantity;
        this.status = OrderStatus.NEW;
    }

    public static Order limit(long orderId, String accountId, String symbol, Side side,
                              long price, long quantity, TimeInForce timeInForce, long timestamp) {
        return new Order(orderId, accountId, symbol, side, OrderType.LIMIT, timeInForce, price, quantity, timestamp);
    }

    public static Order limit(long orderId, String accountId, String symbol, Side side,
                              long price, long quantity, long timestamp) {
        return limit(orderId, accountId, symbol, side, price, quantity, TimeInForce.GTC, timestamp);
    }

    /** Market orders have no price and never rest; GTC is treated as IOC. */
    public static Order market(long orderId, String accountId, String symbol, Side side,
                               long quantity, TimeInForce timeInForce, long timestamp) {
        return new Order(orderId, accountId, symbol, side, OrderType.MARKET, timeInForce, 0L, quantity, timestamp);
    }

    public static Order market(long orderId, String accountId, String symbol, Side side,
                               long quantity, long timestamp) {
        return market(orderId, accountId, symbol, side, quantity, TimeInForce.IOC, timestamp);
    }

    /**
     * Recreates a partially filled resting order from a snapshot.
     *
     * @param remainingQuantity must be &gt; 0 and ≤ quantity
     */
    public static Order restore(long orderId, String accountId, String symbol, Side side, OrderType type,
                                TimeInForce timeInForce, long price, long quantity, long remainingQuantity,
                                long timestamp) {
        if (remainingQuantity <= 0 || remainingQuantity > quantity) {
            throw new IllegalArgumentException("Invalid remaining quantity " + remainingQuantity + " for " + orderId);
        }
        Order o = new Order(orderId, accountId, symbol, side, type, timeInForce, price, quantity, timestamp);
        o.remainingQuantity = remainingQuantity;
        o.status = remainingQuantity == quantity ? OrderStatus.NEW : OrderStatus.PARTIALLY_FILLED;
        return o;
    }

    // ---- state transitions (engine thread only) ----

    /** Applies a fill of {@code qty} lots and updates the status. */
    public void fill(long qty) {
        if (qty <= 0 || qty > remainingQuantity) {
            throw new IllegalArgumentException(
                    "Invalid fill qty " + qty + " for order " + orderId + " (remaining " + remainingQuantity + ")");
        }
        if (status.isTerminal()) {
            throw new IllegalStateException("Cannot fill order " + orderId + " in status " + status);
        }
        remainingQuantity -= qty;
        status = remainingQuantity == 0 ? OrderStatus.FILLED : OrderStatus.PARTIALLY_FILLED;
    }

    public void cancel() {
        if (status.isTerminal()) {
            throw new IllegalStateException("Cannot cancel order " + orderId + " in status " + status);
        }
        status = OrderStatus.CANCELLED;
    }

    public void reject() {
        if (status != OrderStatus.NEW || remainingQuantity != quantity) {
            throw new IllegalStateException("Only a new, unfilled order can be rejected: " + orderId);
        }
        status = OrderStatus.REJECTED;
    }

    // ---- queries ----

    public boolean isBuy() {
        return side == Side.BUY;
    }

    public boolean isMarket() {
        return type == OrderType.MARKET;
    }

    public long filledQuantity() {
        return quantity - remainingQuantity;
    }

    public long orderId() { return orderId; }
    public String accountId() { return accountId; }
    public String symbol() { return symbol; }
    public Side side() { return side; }
    public OrderType type() { return type; }
    public TimeInForce timeInForce() { return timeInForce; }
    public long price() { return price; }
    public long quantity() { return quantity; }
    public long remainingQuantity() { return remainingQuantity; }
    public long timestamp() { return timestamp; }
    public OrderStatus status() { return status; }

    @Override
    public String toString() {
        return "Order{id=" + orderId + ", " + side + " " + type + "/" + timeInForce + " " + symbol
                + (isMarket() ? "" : " @" + price) + ", qty=" + quantity + ", remaining=" + remainingQuantity
                + ", status=" + status + '}';
    }
}
