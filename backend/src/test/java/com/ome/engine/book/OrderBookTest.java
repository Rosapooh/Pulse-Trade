package com.ome.engine.book;

import com.ome.engine.model.Order;
import com.ome.engine.model.Side;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderBookTest {

    private OrderBook book;

    @BeforeEach
    void setUp() {
        book = new OrderBook("BTC-USD");
    }

    private static Order limit(long id, Side side, long price, long qty) {
        return Order.limit(id, "acc", "BTC-USD", side, price, qty, id);
    }

    @Test
    void bestBidIsHighestAndBestAskIsLowest() {
        book.add(limit(1, Side.BUY, 99, 1));
        book.add(limit(2, Side.BUY, 101, 1));
        book.add(limit(3, Side.BUY, 100, 1));
        book.add(limit(4, Side.SELL, 105, 1));
        book.add(limit(5, Side.SELL, 103, 1));
        book.add(limit(6, Side.SELL, 104, 1));

        assertThat(book.bestBid()).isEqualTo(101);
        assertThat(book.bestAsk()).isEqualTo(103);
    }

    @Test
    void emptyBookHasNoBestPrices() {
        assertThat(book.bestBid()).isNull();
        assertThat(book.bestAsk()).isNull();
        assertThat(book.isEmpty()).isTrue();
    }

    @Test
    void removeDeletesOrderAndEmptyLevel() {
        book.add(limit(1, Side.BUY, 100, 2));
        book.add(limit(2, Side.BUY, 99, 3));

        Order removed = book.remove(1);

        assertThat(removed.orderId()).isEqualTo(1);
        assertThat(book.contains(1)).isFalse();
        assertThat(book.bestBid()).isEqualTo(99);
        assertThat(book.levelCount(Side.BUY)).isEqualTo(1);
        assertThat(book.remove(1)).isNull();
    }

    @Test
    void snapshotAggregatesLevelsInPriorityOrderAndRespectsDepth() {
        book.add(limit(1, Side.BUY, 100, 2));
        book.add(limit(2, Side.BUY, 100, 3));
        book.add(limit(3, Side.BUY, 98, 1));
        book.add(limit(4, Side.BUY, 99, 4));
        book.add(limit(5, Side.SELL, 102, 5));
        book.add(limit(6, Side.SELL, 101, 6));

        OrderBookSnapshot snap = book.snapshot(2);

        assertThat(snap.bids()).containsExactly(new LevelView(100, 5, 2), new LevelView(99, 4, 1));
        assertThat(snap.asks()).containsExactly(new LevelView(101, 6, 1), new LevelView(102, 5, 1));
    }

    @Test
    void availableQuantityStopsAtLimitPrice() {
        book.add(limit(1, Side.SELL, 100, 5));
        book.add(limit(2, Side.SELL, 101, 5));
        book.add(limit(3, Side.SELL, 102, 5));

        assertThat(book.availableQuantity(Side.SELL, 101L, Long.MAX_VALUE)).isEqualTo(10);
        assertThat(book.availableQuantity(Side.SELL, 99L, Long.MAX_VALUE)).isZero();
        assertThat(book.availableQuantity(Side.SELL, null, Long.MAX_VALUE)).isEqualTo(15);
    }

    @Test
    void restingFillRemovesFilledOrderAndEmptyLevel() {
        Order o = limit(1, Side.SELL, 100, 5);
        book.add(o);

        o.fill(5);
        book.onRestingFill(o, 5);

        assertThat(book.contains(1)).isFalse();
        assertThat(book.bestAsk()).isNull();
    }

    @Test
    void rejectsMarketDuplicateAndCompletedOrders() {
        Order o = limit(1, Side.BUY, 100, 1);
        book.add(o);

        assertThatThrownBy(() -> book.add(o)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> book.add(Order.market(2, "acc", "BTC-USD", Side.BUY, 1, 2)))
                .isInstanceOf(IllegalArgumentException.class);

        Order cancelled = limit(3, Side.BUY, 100, 1);
        cancelled.cancel();
        assertThatThrownBy(() -> book.add(cancelled)).isInstanceOf(IllegalArgumentException.class);
    }
}
