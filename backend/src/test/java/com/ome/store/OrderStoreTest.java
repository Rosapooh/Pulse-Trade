package com.ome.store;

import com.ome.engine.MatchingEngine;
import com.ome.engine.model.CancelReason;
import com.ome.engine.model.Order;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.Side;
import com.ome.engine.util.IdGenerator;
import com.ome.sequencer.OrderCommand;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OrderStoreTest {

    private static final String BTC = "BTC-USD";

    private final MatchingEngine engine = new MatchingEngine(BTC, new IdGenerator(), () -> 1_000L);
    private final OrderStore store = new OrderStore();
    private long nextId = 1;

    private Order place(String account, Side side, long price, long qty) {
        Order o = Order.limit(nextId++, account, BTC, side, price, qty, 0L);
        store.onProcessed(new OrderCommand.Place(o), engine.process(o));
        return o;
    }

    private void cancel(long orderId) {
        store.onProcessed(new OrderCommand.Cancel(BTC, orderId), engine.cancel(orderId));
    }

    @Test
    void acceptedOrderIsStoredAsNew() {
        Order o = place("alice", Side.BUY, 100, 5);

        OrderView v = store.find(o.orderId()).orElseThrow();
        assertThat(v.status()).isEqualTo(OrderStatus.NEW);
        assertThat(v.accountId()).isEqualTo("alice");
        assertThat(v.quantity()).isEqualTo(5);
        assertThat(v.filledQuantity()).isZero();
        assertThat(v.remainingQuantity()).isEqualTo(5);
        assertThat(v.createdAt()).isEqualTo(1_000L);
    }

    @Test
    void fillsUpdateBothMakerAndTakerWithFillValue() {
        Order maker1 = place("alice", Side.SELL, 100, 2);
        Order maker2 = place("alice", Side.SELL, 101, 5);
        Order taker = place("bob", Side.BUY, 101, 4); // 2 @ 100 + 2 @ 101

        OrderView t = store.find(taker.orderId()).orElseThrow();
        assertThat(t.status()).isEqualTo(OrderStatus.FILLED);
        assertThat(t.filledQuantity()).isEqualTo(4);
        assertThat(t.filledValue()).isEqualTo(2 * 100 + 2 * 101);
        assertThat(t.remainingQuantity()).isZero();

        assertThat(store.find(maker1.orderId()).orElseThrow().status()).isEqualTo(OrderStatus.FILLED);
        OrderView m2 = store.find(maker2.orderId()).orElseThrow();
        assertThat(m2.status()).isEqualTo(OrderStatus.PARTIALLY_FILLED);
        assertThat(m2.remainingQuantity()).isEqualTo(3);
    }

    @Test
    void cancelRecordsReasonAndZeroesRemaining() {
        Order o = place("alice", Side.BUY, 100, 5);
        cancel(o.orderId());

        OrderView v = store.find(o.orderId()).orElseThrow();
        assertThat(v.status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(v.cancelReason()).isEqualTo(CancelReason.USER_REQUESTED);
        assertThat(v.remainingQuantity()).isZero();
    }

    @Test
    void engineRejectedOrdersAreNotStored() {
        Order bad = Order.limit(nextId++, "alice", BTC, Side.BUY, 0, 5, 0L); // invalid price
        store.onProcessed(new OrderCommand.Place(bad), engine.process(bad));

        assertThat(store.find(bad.orderId())).isEmpty();
        assertThat(store.size()).isZero();
    }

    @Test
    void findByAccountFiltersSortsNewestFirstAndLimits() {
        Order a1 = place("alice", Side.BUY, 90, 1);
        Order a2 = place("alice", Side.BUY, 91, 1);
        Order a3 = place("alice", Side.BUY, 92, 1);
        place("bob", Side.BUY, 93, 1);
        cancel(a2.orderId());

        assertThat(store.findByAccount("alice", false, null, 10)).extracting(OrderView::orderId)
                .containsExactly(a3.orderId(), a2.orderId(), a1.orderId());
        assertThat(store.findByAccount("alice", true, null, 10)).extracting(OrderView::orderId)
                .containsExactly(a3.orderId(), a1.orderId());
        assertThat(store.findByAccount("alice", false, null, 2)).hasSize(2);
        assertThat(store.findByAccount("alice", false, "ETH-USD", 10)).isEmpty();
        assertThat(store.findByAccount("nobody", false, null, 10)).isEmpty();
    }
}
