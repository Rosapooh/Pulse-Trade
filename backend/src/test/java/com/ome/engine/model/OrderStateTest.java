package com.ome.engine.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Order's state machine refuses illegal transitions, so engine bugs fail loudly instead of corrupting the book. */
class OrderStateTest {

    private static Order order() {
        return Order.limit(1, "acc", "BTC-USD", Side.BUY, 100, 10, 0);
    }

    @Test
    void fillsMoveThroughPartialToFilled() {
        Order o = order();
        o.fill(4);
        assertThat(o.status()).isEqualTo(OrderStatus.PARTIALLY_FILLED);
        assertThat(o.filledQuantity()).isEqualTo(4);
        o.fill(6);
        assertThat(o.status()).isEqualTo(OrderStatus.FILLED);
        assertThat(o.remainingQuantity()).isZero();
    }

    @Test
    void rejectsInvalidFillQuantities() {
        Order o = order();
        assertThatThrownBy(() -> o.fill(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> o.fill(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> o.fill(11)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void closedOrdersCannotBeFilledOrCancelledAgain() {
        Order cancelled = order();
        cancelled.cancel();
        assertThatThrownBy(() -> cancelled.fill(1)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(cancelled::cancel).isInstanceOf(IllegalStateException.class);

        Order filled = order();
        filled.fill(10);
        assertThatThrownBy(filled::cancel).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void onlyFreshOrdersCanBeRejected() {
        Order partial = order();
        partial.fill(1);
        assertThatThrownBy(partial::reject).isInstanceOf(IllegalStateException.class);

        Order fresh = order();
        fresh.reject();
        assertThat(fresh.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(fresh.status().isTerminal()).isTrue();
    }

    @Test
    void requiredFieldsAreChecked() {
        assertThatThrownBy(() -> Order.limit(1, null, "BTC-USD", Side.BUY, 1, 1, 0)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Order.limit(1, "a", null, Side.BUY, 1, 1, 0)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Order.limit(1, "a", "X", null, 1, 1, 0)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void describesItself() {
        assertThat(order().toString()).contains("BUY LIMIT/GTC BTC-USD @100").contains("qty=10");
        assertThat(Order.market(2, "a", "BTC-USD", Side.SELL, 5, 0).toString()).doesNotContain("@");
        assertThat(Side.BUY.opposite()).isEqualTo(Side.SELL);
        assertThat(Side.SELL.opposite()).isEqualTo(Side.BUY);
    }

    @Test
    void tradeKnowsBuyerAndSeller() {
        Trade buyTaker = new Trade(1, "BTC-USD", 100, 1, 10, 20, Side.BUY, 0);
        assertThat(buyTaker.buyOrderId()).isEqualTo(20);
        assertThat(buyTaker.sellOrderId()).isEqualTo(10);
        Trade sellTaker = new Trade(2, "BTC-USD", 100, 1, 10, 20, Side.SELL, 0);
        assertThat(sellTaker.buyOrderId()).isEqualTo(10);
        assertThat(sellTaker.sellOrderId()).isEqualTo(20);
    }
}
