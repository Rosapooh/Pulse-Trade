package com.ome.engine.book;

import com.ome.engine.model.Order;
import com.ome.engine.model.Side;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Resting limit orders for one symbol.
 *
 * <ul>
 *   <li>Bids: highest price first. Asks: lowest price first.</li>
 *   <li>Price levels in a {@link TreeMap}: O(log n) insert/remove, O(1)-ish best price.</li>
 *   <li>Order id index in a {@link HashMap}: O(1) lookup for cancels.</li>
 * </ul>
 *
 * <p>Not thread-safe: owned by a single engine thread.
 */
public final class OrderBook {

    private final String symbol;
    private final NavigableMap<Long, PriceLevel> bids = new TreeMap<>(Collections.reverseOrder());
    private final NavigableMap<Long, PriceLevel> asks = new TreeMap<>();
    private final Map<Long, Order> ordersById = new HashMap<>();

    public OrderBook(String symbol) {
        this.symbol = symbol;
    }

    /** Places a resting LIMIT order on its side of the book and returns its level. */
    public PriceLevel add(Order order) {
        if (order.isMarket()) {
            throw new IllegalArgumentException("Market orders cannot rest on the book: " + order.orderId());
        }
        if (order.status().isTerminal() || order.remainingQuantity() <= 0) {
            throw new IllegalArgumentException("Cannot rest a completed order: " + order);
        }
        if (ordersById.putIfAbsent(order.orderId(), order) != null) {
            throw new IllegalArgumentException("Duplicate order id on book: " + order.orderId());
        }
        PriceLevel level = sideOf(order.side()).computeIfAbsent(order.price(), PriceLevel::new);
        level.add(order);
        return level;
    }

    /** Removes a resting order by id. Returns the order, or {@code null} if it is not on the book. */
    public Order remove(long orderId) {
        Order order = ordersById.remove(orderId);
        if (order == null) {
            return null;
        }
        NavigableMap<Long, PriceLevel> side = sideOf(order.side());
        PriceLevel level = side.get(order.price());
        level.remove(order);
        if (level.isEmpty()) {
            side.remove(order.price());
        }
        return order;
    }

    /**
     * Records that a resting order was filled by {@code qty}; the caller must already have
     * called {@link Order#fill(long)}. Fully filled orders and empty levels are removed.
     */
    public void onRestingFill(Order order, long qty) {
        NavigableMap<Long, PriceLevel> side = sideOf(order.side());
        PriceLevel level = side.get(order.price());
        if (level == null) {
            throw new IllegalStateException("No level for resting order " + order.orderId());
        }
        level.onFill(order, qty);
        if (order.remainingQuantity() == 0) {
            ordersById.remove(order.orderId());
        }
        if (level.isEmpty()) {
            side.remove(order.price());
        }
    }

    /** Best level on the given side (highest bid / lowest ask), or {@code null} if empty. */
    public PriceLevel bestLevel(Side side) {
        Map.Entry<Long, PriceLevel> e = sideOf(side).firstEntry();
        return e == null ? null : e.getValue();
    }

    public PriceLevel level(Side side, long price) {
        return sideOf(side).get(price);
    }

    /**
     * Total quantity on {@code side} that an incoming order with {@code limitPrice} could
     * trade against, stopping once {@code needed} is reached. Used for FOK checks.
     *
     * @param limitPrice price limit, or {@code null} for a market order (no limit)
     */
    public long availableQuantity(Side side, Long limitPrice, long needed) {
        long total = 0;
        for (PriceLevel level : sideOf(side).values()) {
            if (limitPrice != null && !crosses(side, level.price(), limitPrice)) {
                break;
            }
            total += level.totalQuantity();
            if (total >= needed) {
                break;
            }
        }
        return total;
    }

    /** True if a resting level at {@code levelPrice} on {@code restingSide} trades with {@code limitPrice}. */
    static boolean crosses(Side restingSide, long levelPrice, long limitPrice) {
        return restingSide == Side.SELL ? levelPrice <= limitPrice : levelPrice >= limitPrice;
    }

    public Order getOrder(long orderId) {
        return ordersById.get(orderId);
    }

    public boolean contains(long orderId) {
        return ordersById.containsKey(orderId);
    }

    public Long bestBid() {
        PriceLevel l = bestLevel(Side.BUY);
        return l == null ? null : l.price();
    }

    public Long bestAsk() {
        PriceLevel l = bestLevel(Side.SELL);
        return l == null ? null : l.price();
    }

    /** Aggregated depth (L2) snapshot of up to {@code levels} price levels per side. */
    public OrderBookSnapshot snapshot(int levels) {
        return new OrderBookSnapshot(symbol, depth(bids, levels), depth(asks, levels));
    }

    private static List<LevelView> depth(NavigableMap<Long, PriceLevel> side, int levels) {
        List<LevelView> out = new ArrayList<>(Math.min(levels, side.size()));
        for (PriceLevel level : side.values()) {
            if (out.size() >= levels) {
                break;
            }
            out.add(new LevelView(level.price(), level.totalQuantity(), level.orderCount()));
        }
        return out;
    }

    /**
     * Every resting order in priority order: bids best-first, then asks best-first, FIFO within
     * each level. Re-adding them in this order to an empty book rebuilds an identical book.
     */
    public List<Order> restingOrders() {
        List<Order> out = new ArrayList<>(ordersById.size());
        for (PriceLevel level : bids.values()) {
            out.addAll(level.orders());
        }
        for (PriceLevel level : asks.values()) {
            out.addAll(level.orders());
        }
        return out;
    }

    public int orderCount() {
        return ordersById.size();
    }

    public int levelCount(Side side) {
        return sideOf(side).size();
    }

    public boolean isEmpty() {
        return ordersById.isEmpty();
    }

    public String symbol() {
        return symbol;
    }

    private NavigableMap<Long, PriceLevel> sideOf(Side side) {
        return side == Side.BUY ? bids : asks;
    }
}
