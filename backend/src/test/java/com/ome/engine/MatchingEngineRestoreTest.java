package com.ome.engine;

import com.ome.engine.model.Order;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;
import com.ome.engine.model.Trade;
import com.ome.engine.util.IdGenerator;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MatchingEngineRestoreTest {

    private static final String BTC = "BTC-USD";

    private static MatchingEngine engine() {
        return new MatchingEngine(BTC, new IdGenerator(), () -> 0L);
    }

    @Test
    void restingOrdersAreListedInPriorityOrder() {
        MatchingEngine e = engine();
        e.process(Order.limit(1, "a", BTC, Side.BUY, 99, 1, 0));
        e.process(Order.limit(2, "a", BTC, Side.BUY, 100, 1, 0));
        e.process(Order.limit(3, "a", BTC, Side.BUY, 100, 1, 0));
        e.process(Order.limit(4, "a", BTC, Side.SELL, 102, 1, 0));
        e.process(Order.limit(5, "a", BTC, Side.SELL, 101, 1, 0));

        assertThat(e.book().restingOrders()).extracting(Order::orderId).containsExactly(2L, 3L, 1L, 5L, 4L);
    }

    @Test
    void snapshotRoundTripPreservesPriorityPartialFillsAndTradeCounter() {
        MatchingEngine original = engine();
        original.process(Order.limit(1, "a", BTC, Side.SELL, 100, 10, 0));
        original.process(Order.limit(2, "a", BTC, Side.SELL, 100, 5, 0));
        original.process(Order.limit(3, "b", BTC, Side.BUY, 100, 4, 0)); // order 1 now 6 remaining

        List<Order> resting = original.book().restingOrders().stream()
                .map(o -> Order.restore(o.orderId(), o.accountId(), o.symbol(), o.side(), o.type(), o.timeInForce(),
                        o.price(), o.quantity(), o.remainingQuantity(), o.timestamp()))
                .toList();
        MatchingEngine restored = engine();
        restored.restore(resting, original.lastTradeId(), original.lastTradePrice());

        assertThat(restored.snapshot(10)).isEqualTo(original.snapshot(10));
        assertThat(restored.lastTradePrice()).isEqualTo(100);
        assertThat(restored.book().getOrder(1).status()).isEqualTo(OrderStatus.PARTIALLY_FILLED);

        // Same next command → same trades on both engines (priority + trade ids preserved).
        List<Trade> a = original.process(Order.limit(4, "c", BTC, Side.BUY, 100, 8, 0)).trades();
        List<Trade> b = restored.process(Order.limit(4, "c", BTC, Side.BUY, 100, 8, 0)).trades();
        assertThat(b).isEqualTo(a);
        assertThat(b).extracting(Trade::makerOrderId).containsExactly(1L, 2L);
        assertThat(b).extracting(Trade::tradeId).containsExactly(2L, 3L);
    }

    @Test
    void restoreRequiresAFreshEngine() {
        MatchingEngine e = engine();
        e.process(Order.limit(1, "a", BTC, Side.BUY, 100, 1, 0));

        assertThatThrownBy(() -> e.restore(List.of(), 0, null)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void restoredOrderMustHaveValidRemainingQuantity() {
        assertThatThrownBy(() -> Order.restore(1, "a", BTC, Side.BUY, OrderType.LIMIT, TimeInForce.GTC, 100, 5, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Order.restore(1, "a", BTC, Side.BUY, OrderType.LIMIT, TimeInForce.GTC, 100, 5, 6, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(Order.restore(1, "a", BTC, Side.BUY, OrderType.LIMIT, TimeInForce.GTC, 100, 5, 5, 0).status())
                .isEqualTo(OrderStatus.NEW);
    }

    @Test
    void restoreRejectsOrdersForAnotherSymbol() {
        Order eth = Order.restore(1, "a", "ETH-USD", Side.BUY, OrderType.LIMIT, TimeInForce.GTC, 100, 5, 5, 0);
        assertThatThrownBy(() -> engine().restore(List.of(eth), 0, null)).isInstanceOf(IllegalArgumentException.class);
    }
}
