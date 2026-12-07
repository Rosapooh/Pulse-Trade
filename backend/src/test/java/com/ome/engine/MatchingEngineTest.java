package com.ome.engine;

import com.ome.engine.book.LevelView;
import com.ome.engine.event.BookUpdatedEvent;
import com.ome.engine.event.CancelRejectedEvent;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MatchingEngineTest {

    private static final String SYMBOL = "BTC-USD";
    private static final long NOW = 1_000L;

    private MatchingEngine engine;
    private long nextId;

    @BeforeEach
    void setUp() {
        engine = new MatchingEngine(SYMBOL, new IdGenerator(), () -> NOW);
        nextId = 1;
    }

    // ---- helpers ----

    private Order buy(long price, long qty) {
        return Order.limit(nextId++, "buyer", SYMBOL, Side.BUY, price, qty, NOW);
    }

    private Order sell(long price, long qty) {
        return Order.limit(nextId++, "seller", SYMBOL, Side.SELL, price, qty, NOW);
    }

    private Order limit(Side side, long price, long qty, TimeInForce tif) {
        return Order.limit(nextId++, "acc", SYMBOL, side, price, qty, tif, NOW);
    }

    private Order market(Side side, long qty) {
        return Order.market(nextId++, "acc", SYMBOL, side, qty, NOW);
    }

    private Order rest(Order o) {
        MatchResult r = engine.process(o);
        assertThat(r.trades()).as("setup order should rest without trading").isEmpty();
        return o;
    }

    // ---- resting & basic matching ----

    @Nested
    class Resting {

        @Test
        void limitOrderRestsWhenBookIsEmpty() {
            Order o = buy(100, 5);
            MatchResult r = engine.process(o);

            assertThat(r.events()).hasSize(2);
            assertThat(r.events().get(0)).isInstanceOf(OrderAcceptedEvent.class);
            assertThat(r.events().get(1))
                    .isEqualTo(new BookUpdatedEvent(SYMBOL, Side.BUY, 100, 5, 1, NOW));
            assertThat(o.status()).isEqualTo(OrderStatus.NEW);
            assertThat(engine.book().bestBid()).isEqualTo(100);
        }

        @Test
        void nonCrossingOrdersBothRest() {
            rest(sell(101, 5));
            MatchResult r = engine.process(buy(100, 5));

            assertThat(r.trades()).isEmpty();
            assertThat(engine.book().bestBid()).isEqualTo(100);
            assertThat(engine.book().bestAsk()).isEqualTo(101);
        }
    }

    @Nested
    class Matching {

        @Test
        void exactMatchFillsBothAndEmptiesBook() {
            Order maker = rest(sell(100, 5));
            Order taker = buy(100, 5);

            MatchResult r = engine.process(taker);

            assertThat(r.trades()).containsExactly(
                    new Trade(1, SYMBOL, 100, 5, maker.orderId(), taker.orderId(), Side.BUY, NOW));
            assertThat(maker.status()).isEqualTo(OrderStatus.FILLED);
            assertThat(taker.status()).isEqualTo(OrderStatus.FILLED);
            assertThat(engine.book().isEmpty()).isTrue();
        }

        @Test
        void eventsAreEmittedInOrder() {
            rest(sell(100, 5));
            MatchResult r = engine.process(buy(100, 5));

            assertThat(r.events()).hasExactlyElementsOfTypes(
                    OrderAcceptedEvent.class,
                    TradeExecutedEvent.class,
                    OrderFilledEvent.class,   // maker
                    OrderFilledEvent.class,   // taker
                    BookUpdatedEvent.class);  // ask level removed

            var fills = r.eventsOf(OrderFilledEvent.class);
            assertThat(fills.get(0).maker()).isTrue();
            assertThat(fills.get(1).maker()).isFalse();
            assertThat(r.eventsOf(BookUpdatedEvent.class).get(0).quantity()).isZero();
        }

        @Test
        void tradeExecutesAtMakerPrice() {
            rest(sell(100, 5));
            MatchResult r = engine.process(buy(105, 5));

            assertThat(r.trades()).singleElement().extracting(Trade::price).isEqualTo(100L);
        }

        @Test
        void sellTakerTradesAtBidMakerPrice() {
            rest(buy(105, 5));
            MatchResult r = engine.process(sell(100, 5));

            Trade t = r.trades().get(0);
            assertThat(t.price()).isEqualTo(105);
            assertThat(t.takerSide()).isEqualTo(Side.SELL);
            assertThat(t.sellOrderId()).isEqualTo(2);
            assertThat(t.buyOrderId()).isEqualTo(1);
        }

        @Test
        void takerRemainderRestsOnBook() {
            rest(sell(100, 3));
            Order taker = buy(100, 10);

            MatchResult r = engine.process(taker);

            assertThat(r.trades()).singleElement().extracting(Trade::quantity).isEqualTo(3L);
            assertThat(taker.status()).isEqualTo(OrderStatus.PARTIALLY_FILLED);
            assertThat(taker.remainingQuantity()).isEqualTo(7);
            assertThat(engine.book().bestBid()).isEqualTo(100);
            assertThat(engine.book().bestAsk()).isNull();
            assertThat(r.events().getLast()).isEqualTo(new BookUpdatedEvent(SYMBOL, Side.BUY, 100, 7, 1, NOW));
        }

        @Test
        void makerRemainderStaysWithPriority() {
            Order maker = rest(sell(100, 10));
            rest(sell(100, 4)); // behind maker in the queue

            engine.process(buy(100, 3));

            assertThat(maker.status()).isEqualTo(OrderStatus.PARTIALLY_FILLED);
            assertThat(maker.remainingQuantity()).isEqualTo(7);
            assertThat(engine.book().bestLevel(Side.SELL).head()).isSameAs(maker);
            assertThat(engine.snapshot(1).asks()).containsExactly(new LevelView(100, 11, 2));
        }

        @Test
        void sweepsMultipleLevelsUpToLimitPrice() {
            rest(sell(100, 2));
            rest(sell(101, 3));
            rest(sell(102, 4));
            rest(sell(103, 5));

            Order taker = buy(102, 20);
            MatchResult r = engine.process(taker);

            assertThat(r.trades()).extracting(Trade::price).containsExactly(100L, 101L, 102L);
            assertThat(r.trades()).extracting(Trade::quantity).containsExactly(2L, 3L, 4L);
            assertThat(taker.remainingQuantity()).isEqualTo(11);
            assertThat(engine.book().bestAsk()).isEqualTo(103);
            assertThat(engine.book().bestBid()).isEqualTo(102);

            // one BookUpdated per touched ask level, plus one for the resting bid
            assertThat(r.eventsOf(BookUpdatedEvent.class)).containsExactly(
                    new BookUpdatedEvent(SYMBOL, Side.SELL, 100, 0, 0, NOW),
                    new BookUpdatedEvent(SYMBOL, Side.SELL, 101, 0, 0, NOW),
                    new BookUpdatedEvent(SYMBOL, Side.SELL, 102, 0, 0, NOW),
                    new BookUpdatedEvent(SYMBOL, Side.BUY, 102, 11, 1, NOW));
        }

        @Test
        void sellSweepsBidsFromHighestDown() {
            rest(buy(98, 1));
            rest(buy(100, 1));
            rest(buy(99, 1));

            MatchResult r = engine.process(sell(98, 3));

            assertThat(r.trades()).extracting(Trade::price).containsExactly(100L, 99L, 98L);
            assertThat(engine.book().isEmpty()).isTrue();
        }
    }

    @Nested
    class Priority {

        @Test
        void samePriceMatchesOldestFirst() {
            Order first = rest(sell(100, 5));
            Order second = rest(sell(100, 5));
            Order third = rest(sell(100, 5));

            MatchResult r = engine.process(buy(100, 7));

            assertThat(r.trades()).extracting(Trade::makerOrderId)
                    .containsExactly(first.orderId(), second.orderId());
            assertThat(first.status()).isEqualTo(OrderStatus.FILLED);
            assertThat(second.remainingQuantity()).isEqualTo(3);
            assertThat(third.remainingQuantity()).isEqualTo(5);
        }

        @Test
        void betterPriceBeatsEarlierTime() {
            Order early = rest(sell(101, 5));
            Order laterButBetter = rest(sell(100, 5));

            MatchResult r = engine.process(buy(101, 5));

            assertThat(r.trades()).singleElement().extracting(Trade::makerOrderId)
                    .isEqualTo(laterButBetter.orderId());
            assertThat(early.status()).isEqualTo(OrderStatus.NEW);
        }
    }

    // ---- order types / time in force ----

    @Nested
    class MarketOrders {

        @Test
        void marketOrderSweepsBookRegardlessOfPrice() {
            rest(sell(100, 2));
            rest(sell(500, 3));

            Order m = market(Side.BUY, 5);
            MatchResult r = engine.process(m);

            assertThat(r.trades()).extracting(Trade::price).containsExactly(100L, 500L);
            assertThat(m.status()).isEqualTo(OrderStatus.FILLED);
        }

        @Test
        void marketRemainderIsCancelledNeverRests() {
            rest(sell(100, 2));
            Order m = market(Side.BUY, 5);

            MatchResult r = engine.process(m);

            assertThat(r.events().getLast())
                    .isEqualTo(new OrderCancelledEvent(m.orderId(), "acc", SYMBOL, 3, CancelReason.UNFILLED_REMAINDER, NOW));
            assertThat(m.status()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(m.filledQuantity()).isEqualTo(2);
            assertThat(engine.book().isEmpty()).isTrue();
        }

        @Test
        void marketOrderOnEmptyBookIsCancelled() {
            Order m = market(Side.SELL, 5);
            MatchResult r = engine.process(m);

            assertThat(r.trades()).isEmpty();
            assertThat(r.eventsOf(OrderCancelledEvent.class)).singleElement()
                    .extracting(OrderCancelledEvent::cancelledQuantity).isEqualTo(5L);
            assertThat(m.status()).isEqualTo(OrderStatus.CANCELLED);
        }

        @Test
        void marketOrderWithGtcStillDoesNotRest() {
            Order m = Order.market(nextId++, "acc", SYMBOL, Side.BUY, 5, TimeInForce.GTC, NOW);
            engine.process(m);

            assertThat(m.status()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(engine.book().isEmpty()).isTrue();
        }
    }

    @Nested
    class ImmediateOrCancel {

        @Test
        void iocFillsAvailableAndCancelsRest() {
            rest(sell(100, 3));
            Order ioc = limit(Side.BUY, 100, 10, TimeInForce.IOC);

            MatchResult r = engine.process(ioc);

            assertThat(r.trades()).singleElement().extracting(Trade::quantity).isEqualTo(3L);
            assertThat(r.eventsOf(OrderCancelledEvent.class)).singleElement()
                    .extracting(OrderCancelledEvent::cancelledQuantity).isEqualTo(7L);
            assertThat(ioc.status()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(engine.book().bestBid()).isNull();
        }

        @Test
        void iocWithNoCrossIsCancelledWithoutTrading() {
            rest(sell(101, 3));
            Order ioc = limit(Side.BUY, 100, 5, TimeInForce.IOC);

            MatchResult r = engine.process(ioc);

            assertThat(r.trades()).isEmpty();
            assertThat(ioc.status()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(engine.book().orderCount()).isEqualTo(1);
        }
    }

    @Nested
    class FillOrKill {

        @Test
        void fokFillsCompletelyAcrossLevels() {
            rest(sell(100, 3));
            rest(sell(101, 3));
            Order fok = limit(Side.BUY, 101, 6, TimeInForce.FOK);

            MatchResult r = engine.process(fok);

            assertThat(r.trades()).hasSize(2);
            assertThat(fok.status()).isEqualTo(OrderStatus.FILLED);
        }

        @Test
        void fokWithInsufficientLiquidityIsKilledWithoutTrading() {
            Order maker = rest(sell(100, 3));
            Order fok = limit(Side.BUY, 100, 5, TimeInForce.FOK);

            MatchResult r = engine.process(fok);

            assertThat(r.trades()).isEmpty();
            assertThat(r.eventsOf(OrderCancelledEvent.class)).singleElement()
                    .extracting(OrderCancelledEvent::reason).isEqualTo(CancelReason.FOK_NOT_FILLABLE);
            assertThat(fok.status()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(maker.remainingQuantity()).isEqualTo(3); // book untouched
        }

        @Test
        void fokIgnoresLiquidityBeyondItsLimitPrice() {
            rest(sell(100, 3));
            rest(sell(102, 10));
            Order fok = limit(Side.BUY, 101, 5, TimeInForce.FOK);

            MatchResult r = engine.process(fok);

            assertThat(r.trades()).isEmpty();
            assertThat(fok.status()).isEqualTo(OrderStatus.CANCELLED);
        }

        @Test
        void marketFokUsesWholeBook() {
            rest(sell(100, 3));
            rest(sell(900, 3));
            Order fok = Order.market(nextId++, "acc", SYMBOL, Side.BUY, 6, TimeInForce.FOK, NOW);

            engine.process(fok);

            assertThat(fok.status()).isEqualTo(OrderStatus.FILLED);
        }
    }

    // ---- cancel ----

    @Nested
    class Cancel {

        @Test
        void cancelRemovesRestingOrder() {
            Order o = rest(buy(100, 5));

            MatchResult r = engine.cancel(o.orderId());

            assertThat(r.events()).containsExactly(
                    new OrderCancelledEvent(o.orderId(), "buyer", SYMBOL, 5, CancelReason.USER_REQUESTED, NOW),
                    new BookUpdatedEvent(SYMBOL, Side.BUY, 100, 0, 0, NOW));
            assertThat(o.status()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(engine.book().isEmpty()).isTrue();
        }

        @Test
        void cancelOneOfTwoAtLevelReportsRemainingQuantity() {
            Order a = rest(buy(100, 5));
            rest(buy(100, 2));

            MatchResult r = engine.cancel(a.orderId());

            assertThat(r.eventsOf(BookUpdatedEvent.class)).containsExactly(
                    new BookUpdatedEvent(SYMBOL, Side.BUY, 100, 2, 1, NOW));
        }

        @Test
        void cancelPartiallyFilledOrderCancelsOnlyRemainder() {
            Order maker = rest(sell(100, 10));
            engine.process(buy(100, 4));

            MatchResult r = engine.cancel(maker.orderId());

            assertThat(r.eventsOf(OrderCancelledEvent.class)).singleElement()
                    .extracting(OrderCancelledEvent::cancelledQuantity).isEqualTo(6L);
            assertThat(maker.filledQuantity()).isEqualTo(4);
        }

        @Test
        void cancelUnknownOrderIsRejected() {
            MatchResult r = engine.cancel(999);

            assertThat(r.events()).containsExactly(
                    new CancelRejectedEvent(999, SYMBOL, RejectReason.UNKNOWN_ORDER, NOW));
        }

        @Test
        void cancelFilledOrderIsRejected() {
            Order maker = rest(sell(100, 5));
            engine.process(buy(100, 5));

            MatchResult r = engine.cancel(maker.orderId());

            assertThat(r.events()).singleElement().isInstanceOf(CancelRejectedEvent.class);
        }

        @Test
        void cancelledOrderIsNotMatched() {
            Order o = rest(sell(100, 5));
            engine.cancel(o.orderId());

            MatchResult r = engine.process(buy(100, 5));

            assertThat(r.trades()).isEmpty();
        }
    }

    // ---- validation ----

    @Nested
    class Rejections {

        @Test
        void rejectsWrongSymbol() {
            Order o = Order.limit(nextId++, "acc", "ETH-USD", Side.BUY, 100, 1, NOW);
            assertRejected(o, RejectReason.WRONG_SYMBOL);
        }

        @Test
        void rejectsNonPositiveQuantity() {
            assertRejected(buy(100, 0), RejectReason.INVALID_QUANTITY);
            assertRejected(buy(100, -5), RejectReason.INVALID_QUANTITY);
        }

        @Test
        void rejectsNonPositiveLimitPrice() {
            assertRejected(buy(0, 1), RejectReason.INVALID_PRICE);
            assertRejected(sell(-1, 1), RejectReason.INVALID_PRICE);
        }

        @Test
        void rejectsDuplicateIdOfRestingOrder() {
            rest(Order.limit(42, "acc", SYMBOL, Side.BUY, 100, 1, NOW));
            assertRejected(Order.limit(42, "acc", SYMBOL, Side.BUY, 99, 1, NOW), RejectReason.DUPLICATE_ORDER_ID);
        }

        @Test
        void resubmittingAProcessedOrderObjectFails() {
            Order o = rest(buy(100, 1));
            assertThatThrownBy(() -> engine.process(o)).isInstanceOf(IllegalArgumentException.class);
            // the resting order must be left untouched
            assertThat(o.status()).isEqualTo(OrderStatus.NEW);
            assertThat(engine.book().contains(o.orderId())).isTrue();
        }

        private void assertRejected(Order o, RejectReason reason) {
            MatchResult r = engine.process(o);
            assertThat(r.events()).containsExactly(
                    new OrderRejectedEvent(o.orderId(), o.accountId(), o.symbol(), reason, NOW));
            assertThat(o.status()).isEqualTo(OrderStatus.REJECTED);
        }
    }

    // ---- misc ----

    @Test
    void tradeIdsIncreaseAndLastTradePriceIsTracked() {
        assertThat(engine.lastTradePrice()).isNull();
        rest(sell(100, 1));
        rest(sell(101, 1));

        MatchResult r = engine.process(buy(101, 2));

        assertThat(r.trades()).extracting(Trade::tradeId).containsExactly(1L, 2L);
        assertThat(engine.lastTradePrice()).isEqualTo(101);
    }
}
