package com.ome.engine.book;

import com.ome.engine.model.Order;
import com.ome.engine.model.Side;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PriceLevelTest {

    private static Order sell(long id, long price, long qty) {
        return Order.limit(id, "acc", "BTC-USD", Side.SELL, price, qty, id);
    }

    @Test
    void keepsOrdersInFifoOrderAndTracksTotal() {
        PriceLevel level = new PriceLevel(100);
        level.add(sell(1, 100, 5));
        level.add(sell(2, 100, 3));
        level.add(sell(3, 100, 2));

        assertThat(level.head().orderId()).isEqualTo(1);
        assertThat(level.totalQuantity()).isEqualTo(10);
        assertThat(level.orderCount()).isEqualTo(3);
        assertThat(level.orders()).extracting(Order::orderId).containsExactly(1L, 2L, 3L);
    }

    @Test
    void removeFromMiddlePreservesOrder() {
        PriceLevel level = new PriceLevel(100);
        Order a = sell(1, 100, 5);
        Order b = sell(2, 100, 3);
        Order c = sell(3, 100, 2);
        level.add(a);
        level.add(b);
        level.add(c);

        assertThat(level.remove(b)).isTrue();
        assertThat(level.remove(b)).isFalse();
        assertThat(level.orders()).extracting(Order::orderId).containsExactly(1L, 3L);
        assertThat(level.totalQuantity()).isEqualTo(7);
    }

    @Test
    void partialFillReducesTotalAndKeepsOrder() {
        PriceLevel level = new PriceLevel(100);
        Order a = sell(1, 100, 5);
        level.add(a);

        a.fill(2);
        level.onFill(a, 2);

        assertThat(level.totalQuantity()).isEqualTo(3);
        assertThat(level.head()).isSameAs(a);
    }

    @Test
    void fullFillRemovesOrder() {
        PriceLevel level = new PriceLevel(100);
        Order a = sell(1, 100, 5);
        Order b = sell(2, 100, 4);
        level.add(a);
        level.add(b);

        a.fill(5);
        level.onFill(a, 5);

        assertThat(level.head()).isSameAs(b);
        assertThat(level.totalQuantity()).isEqualTo(4);
        assertThat(level.orderCount()).isEqualTo(1);
    }

    @Test
    void rejectsOrderAtDifferentPriceOrDuplicate() {
        PriceLevel level = new PriceLevel(100);
        Order a = sell(1, 100, 5);
        level.add(a);

        assertThatThrownBy(() -> level.add(sell(2, 101, 1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> level.add(a)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void emptyLevelHasNoHead() {
        PriceLevel level = new PriceLevel(100);
        assertThat(level.isEmpty()).isTrue();
        assertThat(level.head()).isNull();
    }
}
