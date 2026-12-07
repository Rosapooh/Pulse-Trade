package com.ome.store;

import com.ome.engine.MatchResult;
import com.ome.engine.event.EngineEvent;
import com.ome.engine.event.OrderAcceptedEvent;
import com.ome.engine.event.OrderCancelledEvent;
import com.ome.engine.event.OrderFilledEvent;
import com.ome.engine.model.OrderStatus;
import com.ome.sequencer.EngineListener;
import com.ome.sequencer.OrderCommand;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory read model of all orders, built from engine events.
 *
 * <p>Writes happen on engine threads (one per symbol, so a given order is only ever written by
 * one thread); reads happen on HTTP threads. Views are immutable and swapped atomically.
 *
 * <p>Holds every order seen since startup plus the open orders restored at startup. Older,
 * closed orders are read from the database ({@code OrderRepository}).
 */
public class OrderStore implements EngineListener {

    private final Map<Long, OrderView> orders = new ConcurrentHashMap<>();
    private final Map<String, Set<Long>> orderIdsByAccount = new ConcurrentHashMap<>();

    @Override
    public void onProcessed(OrderCommand command, MatchResult result) {
        for (EngineEvent event : result.events()) {
            apply(event);
        }
    }

    void apply(EngineEvent event) {
        switch (event) {
            case OrderAcceptedEvent e -> {
                orders.put(e.orderId(), new OrderView(e.orderId(), e.accountId(), e.symbol(), e.side(), e.type(),
                        e.timeInForce(), e.price(), e.quantity(), 0, 0, OrderStatus.NEW, null,
                        e.timestamp(), e.timestamp()));
                orderIdsByAccount.computeIfAbsent(e.accountId(), k -> ConcurrentHashMap.newKeySet()).add(e.orderId());
            }
            case OrderFilledEvent e ->
                    orders.computeIfPresent(e.orderId(), (id, v) ->
                            v.withFill(e.fillPrice(), e.fillQuantity(), e.status(), e.timestamp()));
            case OrderCancelledEvent e ->
                    orders.computeIfPresent(e.orderId(), (id, v) -> v.withCancel(e.reason(), e.timestamp()));
            default -> {
                // trades, book updates, rejections: not part of an order's state
            }
        }
    }

    /**
     * The state of a newly placed order <b>as of the end of the command that placed it</b>, built
     * from that command's events alone. Unlike {@link #find}, it is not affected by later commands
     * on the engine thread, so it always agrees with the trades of the same result.
     */
    public static Optional<OrderView> stateAfter(MatchResult placementResult, long orderId) {
        OrderStore scratch = new OrderStore();
        placementResult.events().forEach(scratch::apply);
        return scratch.find(orderId);
    }

    /** Seeds the store with orders restored from a snapshot (startup recovery only). */
    public void restore(Collection<OrderView> views) {
        for (OrderView v : views) {
            orders.put(v.orderId(), v);
            orderIdsByAccount.computeIfAbsent(v.accountId(), k -> ConcurrentHashMap.newKeySet()).add(v.orderId());
        }
    }

    public Optional<OrderView> find(long orderId) {
        return Optional.ofNullable(orders.get(orderId));
    }

    /** An account's orders, newest first. */
    public List<OrderView> findByAccount(String accountId, boolean openOnly, String symbol, int limit) {
        return orderIdsByAccount.getOrDefault(accountId, Set.of()).stream()
                .map(orders::get)
                .filter(v -> v != null)
                .filter(v -> !openOnly || !v.status().isTerminal())
                .filter(v -> symbol == null || symbol.equals(v.symbol()))
                .sorted(Comparator.comparingLong(OrderView::orderId).reversed())
                .limit(limit)
                .toList();
    }

    /** Every open (resting) order, for rebuilding account holds at startup. */
    public List<OrderView> openOrders() {
        return orders.values().stream().filter(v -> !v.status().isTerminal()).toList();
    }

    public int size() {
        return orders.size();
    }
}
