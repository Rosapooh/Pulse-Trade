package com.ome.engine;

import com.ome.engine.book.OrderBook;
import com.ome.engine.book.OrderBookSnapshot;
import com.ome.engine.book.PriceLevel;
import com.ome.engine.event.BookUpdatedEvent;
import com.ome.engine.event.CancelRejectedEvent;
import com.ome.engine.event.EngineEvent;
import com.ome.engine.event.OrderAcceptedEvent;
import com.ome.engine.event.OrderCancelledEvent;
import com.ome.engine.event.OrderFilledEvent;
import com.ome.engine.event.OrderRejectedEvent;
import com.ome.engine.event.TradeExecutedEvent;
import com.ome.engine.model.CancelReason;
import com.ome.engine.model.Order;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.RejectReason;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;
import com.ome.engine.model.Trade;
import com.ome.engine.util.IdGenerator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Price-time priority matching engine for a single symbol.
 *
 * <p>Rules:
 * <ul>
 *   <li>An incoming order matches the best opposite price first; at the same price, the oldest order first.</li>
 *   <li>Trades execute at the resting (maker) order's price.</li>
 *   <li>LIMIT/GTC remainder rests on the book. MARKET and IOC remainders are cancelled.</li>
 *   <li>FOK orders trade in full or are cancelled without trading.</li>
 * </ul>
 *
 * <p><b>Threading:</b> not thread-safe. All calls for one symbol must come from one thread
 * (the per-symbol sequencer, Phase 3). This keeps matching lock-free and deterministic.
 *
 * <p>Engine checks here are structural only (symbol, quantity, price, duplicate id). Business
 * validation (tick/lot size, risk limits) happens before an order reaches the engine (Phase 4).
 */
public final class MatchingEngine {

    private final String symbol;
    private final OrderBook book;
    private final IdGenerator tradeIds;
    private final LongSupplier clock;

    private Long lastTradePrice;

    public MatchingEngine(String symbol, IdGenerator tradeIds, LongSupplier clock) {
        this.symbol = Objects.requireNonNull(symbol, "symbol");
        this.tradeIds = Objects.requireNonNull(tradeIds, "tradeIds");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.book = new OrderBook(symbol);
    }

    public MatchingEngine(String symbol) {
        this(symbol, new IdGenerator(), System::currentTimeMillis);
    }

    /** Submits a new order: validate, match, then rest or cancel the remainder. */
    public MatchResult process(Order order) {
        return process(order, clock.getAsLong());
    }

    /**
     * Same as {@link #process(Order)} with an explicit event timestamp. The sequencer passes the
     * journaled timestamp so replaying the journal reproduces identical events.
     */
    public MatchResult process(Order order, long now) {
        Objects.requireNonNull(order, "order");
        // Guard against re-submitting an order instance the engine already owns (e.g. one resting
        // on the book). A *different* order that merely reuses an id is rejected normally below.
        if (order.status() != OrderStatus.NEW || order.filledQuantity() != 0
                || book.getOrder(order.orderId()) == order) {
            throw new IllegalArgumentException("Order was already processed: " + order);
        }
        List<EngineEvent> events = new ArrayList<>();

        RejectReason reject = validate(order);
        if (reject != null) {
            order.reject();
            events.add(new OrderRejectedEvent(order.orderId(), order.accountId(), order.symbol(), reject, now));
            return new MatchResult(events);
        }

        events.add(OrderAcceptedEvent.of(order, now));

        if (order.timeInForce() == TimeInForce.FOK && !canFillCompletely(order)) {
            order.cancel();
            events.add(new OrderCancelledEvent(order.orderId(), order.accountId(), symbol,
                    order.remainingQuantity(), CancelReason.FOK_NOT_FILLABLE, now));
            return new MatchResult(events);
        }

        match(order, now, events);

        if (order.remainingQuantity() > 0) {
            if (restsOnBook(order)) {
                PriceLevel level = book.add(order);
                events.add(levelUpdate(order.side(), level, now));
            } else {
                long unfilled = order.remainingQuantity();
                order.cancel();
                events.add(new OrderCancelledEvent(order.orderId(), order.accountId(), symbol,
                        unfilled, CancelReason.UNFILLED_REMAINDER, now));
            }
        }
        return new MatchResult(events);
    }

    /** Cancels a resting order by id. */
    public MatchResult cancel(long orderId) {
        return cancel(orderId, clock.getAsLong());
    }

    /** Same as {@link #cancel(long)} with an explicit event timestamp (for deterministic replay). */
    public MatchResult cancel(long orderId, long now) {
        Order order = book.remove(orderId);
        if (order == null) {
            return new MatchResult(List.of(
                    new CancelRejectedEvent(orderId, symbol, RejectReason.UNKNOWN_ORDER, now)));
        }
        long cancelled = order.remainingQuantity();
        order.cancel();

        PriceLevel level = book.level(order.side(), order.price());
        BookUpdatedEvent update = level == null
                ? new BookUpdatedEvent(symbol, order.side(), order.price(), 0, 0, now)
                : levelUpdate(order.side(), level, now);

        return new MatchResult(List.of(
                new OrderCancelledEvent(orderId, order.accountId(), symbol, cancelled, CancelReason.USER_REQUESTED, now),
                update));
    }

    // ---------------------------------------------------------------- matching

    private void match(Order taker, long now, List<EngineEvent> events) {
        Side makerSide = taker.side().opposite();
        // Levels touched during this sweep, so each gets exactly one BookUpdated event at the end.
        Map<Long, PriceLevel> touched = new LinkedHashMap<>();

        PriceLevel level = book.bestLevel(makerSide);
        while (taker.remainingQuantity() > 0 && level != null && crosses(taker, level.price())) {
            touched.putIfAbsent(level.price(), level);
            Order maker = level.head();
            long qty = Math.min(taker.remainingQuantity(), maker.remainingQuantity());
            long price = level.price();

            maker.fill(qty);
            taker.fill(qty);
            book.onRestingFill(maker, qty);

            Trade trade = new Trade(tradeIds.next(), symbol, price, qty,
                    maker.orderId(), taker.orderId(), taker.side(), now);
            lastTradePrice = price;

            events.add(new TradeExecutedEvent(trade));
            events.add(fillEvent(maker, trade, true, now));
            events.add(fillEvent(taker, trade, false, now));

            level = book.bestLevel(makerSide);
        }

        for (PriceLevel t : touched.values()) {
            events.add(levelUpdate(makerSide, t, now));
        }
    }

    private boolean crosses(Order taker, long levelPrice) {
        if (taker.isMarket()) {
            return true;
        }
        return taker.isBuy() ? levelPrice <= taker.price() : levelPrice >= taker.price();
    }

    private boolean canFillCompletely(Order order) {
        Long limit = order.isMarket() ? null : order.price();
        return book.availableQuantity(order.side().opposite(), limit, order.quantity()) >= order.quantity();
    }

    private static boolean restsOnBook(Order order) {
        return !order.isMarket() && order.timeInForce() == TimeInForce.GTC;
    }

    private RejectReason validate(Order order) {
        if (!symbol.equals(order.symbol())) {
            return RejectReason.WRONG_SYMBOL;
        }
        if (order.quantity() <= 0) {
            return RejectReason.INVALID_QUANTITY;
        }
        if (!order.isMarket() && order.price() <= 0) {
            return RejectReason.INVALID_PRICE;
        }
        if (book.contains(order.orderId())) {
            return RejectReason.DUPLICATE_ORDER_ID;
        }
        return null;
    }

    private OrderFilledEvent fillEvent(Order o, Trade t, boolean maker, long now) {
        return new OrderFilledEvent(o.orderId(), o.accountId(), symbol, t.tradeId(), t.price(), t.quantity(),
                o.remainingQuantity(), o.status(), maker, now);
    }

    private BookUpdatedEvent levelUpdate(Side side, PriceLevel level, long now) {
        // A removed level still reports its final state: quantity 0, orderCount 0.
        return new BookUpdatedEvent(symbol, side, level.price(), level.totalQuantity(), level.orderCount(), now);
    }

    // ---------------------------------------------------------------- recovery

    /**
     * Rebuilds state from a snapshot. Orders must be given in book priority order (as returned
     * by {@link OrderBook#restingOrders()}) so time priority within each level is preserved.
     *
     * @throws IllegalStateException if the book is not empty
     */
    public void restore(List<Order> restingOrders, long lastTradeId, Long lastTradePrice) {
        if (!book.isEmpty() || tradeIds.current() != 0) {
            throw new IllegalStateException("Can only restore into a fresh engine: " + symbol);
        }
        for (Order o : restingOrders) {
            if (!symbol.equals(o.symbol())) {
                throw new IllegalArgumentException("Order " + o.orderId() + " is for " + o.symbol());
            }
            book.add(o);
        }
        tradeIds.advanceTo(lastTradeId);
        this.lastTradePrice = lastTradePrice;
    }

    /** Last trade id issued by this engine (0 if none). Trade ids are per symbol. */
    public long lastTradeId() {
        return tradeIds.current();
    }

    // ---------------------------------------------------------------- queries

    public OrderBookSnapshot snapshot(int levels) {
        return book.snapshot(levels);
    }

    /** Last traded price in ticks, or {@code null} if nothing has traded yet. */
    public Long lastTradePrice() {
        return lastTradePrice;
    }

    public String symbol() {
        return symbol;
    }

    /** Direct book access for queries and tests; must only be used on the engine thread. */
    public OrderBook book() {
        return book;
    }
}
