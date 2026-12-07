package com.ome.engine;

import com.ome.engine.event.EngineEvent;
import com.ome.engine.model.Order;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;
import com.ome.engine.model.Trade;
import com.ome.engine.util.IdGenerator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Randomized stress test: feeds thousands of random orders and cancels into the engine
 * and checks invariants that must hold after every single command.
 */
class MatchingEngineInvariantsTest {

    private static final String SYMBOL = "BTC-USD";
    private static final int COMMANDS = 5_000;

    @ParameterizedTest
    @ValueSource(longs = {1L, 42L, 2026L, 987_654_321L})
    void invariantsHoldUnderRandomFlow(long seed) {
        run(seed, true);
    }

    @ParameterizedTest
    @ValueSource(longs = {7L, 123L})
    void sameInputProducesIdenticalOutput(long seed) {
        List<EngineEvent> first = run(seed, false);
        List<EngineEvent> second = run(seed, false);

        assertThat(first).isNotEmpty();
        assertThat(second).isEqualTo(first);
    }

    private List<EngineEvent> run(long seed, boolean checkInvariants) {
        Random rnd = new Random(seed);
        MatchingEngine engine = new MatchingEngine(SYMBOL, new IdGenerator(), () -> 0L);
        Map<Long, Order> all = new HashMap<>();
        Map<Long, Long> tradedQty = new HashMap<>();
        List<Long> liveIds = new ArrayList<>();
        List<EngineEvent> allEvents = new ArrayList<>();
        long nextId = 1;

        for (int i = 0; i < COMMANDS; i++) {
            MatchResult result;
            if (!liveIds.isEmpty() && rnd.nextInt(10) < 2) {
                long id = liveIds.remove(rnd.nextInt(liveIds.size()));
                result = engine.cancel(id);
            } else {
                Order o = randomOrder(rnd, nextId++);
                all.put(o.orderId(), o);
                result = engine.process(o);
                liveIds.add(o.orderId());
            }
            allEvents.addAll(result.events());

            for (Trade t : result.trades()) {
                tradedQty.merge(t.makerOrderId(), t.quantity(), Long::sum);
                tradedQty.merge(t.takerOrderId(), t.quantity(), Long::sum);
            }
            liveIds.removeIf(id -> !engine.book().contains(id));

            if (checkInvariants) {
                assertInvariants(engine, all, tradedQty);
            }
        }
        return allEvents;
    }

    private static Order randomOrder(Random rnd, long id) {
        Side side = rnd.nextBoolean() ? Side.BUY : Side.SELL;
        long qty = 1 + rnd.nextInt(20);
        int kind = rnd.nextInt(100);
        if (kind < 10) {
            return Order.market(id, "acc" + rnd.nextInt(5), SYMBOL, side, qty, 0L);
        }
        TimeInForce tif = kind < 80 ? TimeInForce.GTC : kind < 90 ? TimeInForce.IOC : TimeInForce.FOK;
        long price = 95 + rnd.nextInt(11); // 95..105: lots of crossing
        return Order.limit(id, "acc" + rnd.nextInt(5), SYMBOL, side, price, qty, tif, 0L);
    }

    private static void assertInvariants(MatchingEngine engine, Map<Long, Order> all, Map<Long, Long> tradedQty) {
        // 1. The book is never crossed.
        Long bid = engine.book().bestBid();
        Long ask = engine.book().bestAsk();
        if (bid != null && ask != null) {
            assertThat(bid).as("best bid must be below best ask").isLessThan(ask);
        }

        for (Order o : all.values()) {
            // 2. Quantity is conserved: filled + remaining == original.
            assertThat(o.filledQuantity() + o.remainingQuantity()).isEqualTo(o.quantity());
            // 3. Filled quantity equals the sum of the order's trades.
            assertThat(o.filledQuantity()).isEqualTo(tradedQty.getOrDefault(o.orderId(), 0L));
            // 4. Only live GTC limit orders rest on the book.
            boolean onBook = engine.book().contains(o.orderId());
            boolean shouldRest = !o.status().isTerminal();
            assertThat(onBook).as("order %s on book", o).isEqualTo(shouldRest);
            if (onBook) {
                assertThat(o.isMarket()).isFalse();
                assertThat(o.timeInForce()).isEqualTo(TimeInForce.GTC);
            }
            // 5. FOK orders are all-or-nothing.
            if (o.timeInForce() == TimeInForce.FOK) {
                assertThat(o.status()).isIn(OrderStatus.FILLED, OrderStatus.CANCELLED);
                assertThat(o.filledQuantity()).isIn(0L, o.quantity());
            }
        }
    }
}
