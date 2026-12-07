package com.ome.service;

import com.ome.api.dto.PlaceOrderRequest;
import com.ome.api.mapper.DtoMapper;
import com.ome.domain.Instrument;
import com.ome.domain.InstrumentRegistry;
import com.ome.engine.MatchResult;
import com.ome.engine.MatchingEngine;
import com.ome.engine.event.CancelRejectedEvent;
import com.ome.engine.event.OrderRejectedEvent;
import com.ome.engine.model.Order;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.RejectReason;
import com.ome.engine.model.Side;
import com.ome.engine.util.IdGenerator;
import com.ome.exception.EngineTimeoutException;
import com.ome.exception.OrderNotCancellableException;
import com.ome.exception.OrderRejectedException;
import com.ome.marketdata.ReferencePriceService;
import com.ome.persistence.OrderRepository;
import com.ome.sequencer.OrderCommand;
import com.ome.sequencer.SequencerManager;
import com.ome.store.OrderStore;
import com.ome.validation.OrderValidator;
import com.ome.validation.RiskChecker;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The unhappy paths of order entry, which the end-to-end tests can't easily provoke:
 * a stuck engine, a fill racing a cancel, an engine-level rejection, an interrupted thread.
 */
class OrderServiceFailurePathsTest {

    private static final String BTC = "BTC-USD";

    private final InstrumentRegistry instruments = new InstrumentRegistry(List.of(
            new Instrument(BTC, new BigDecimal("0.01"), new BigDecimal("0.0001"))));
    private final SequencerManager sequencers = mock(SequencerManager.class);
    private final OrderRepository repository = mock(OrderRepository.class);
    private final OrderStore store = new OrderStore();
    private final OrderService service = new OrderService(new OrderValidator(instruments), new RiskChecker(), sequencers,
            store, repository, new IdGenerator(), new DtoMapper(instruments),
            Clock.fixed(Instant.parse("2026-12-06T10:00:00Z"), ZoneOffset.UTC), Duration.ofMillis(100),
            // no live feed and no fallback: the band falls back to the (mocked) last trade price
            new ReferencePriceService(null, List.of(BTC), Map.of(), Duration.ofSeconds(30), Clock.systemUTC()),
            null); // balances disabled here

    private static PlaceOrderRequest buy() {
        return new PlaceOrderRequest(BTC, Side.BUY, OrderType.LIMIT, null, new BigDecimal("50000"), new BigDecimal("1"));
    }

    /** Puts a resting order into the read model, as the engine listener would. */
    private Order restInStore(long orderId) {
        MatchingEngine engine = new MatchingEngine(BTC);
        Order o = Order.limit(orderId, "alice", BTC, Side.BUY, 5_000_000, 10_000, 0L);
        store.onProcessed(new OrderCommand.Place(o), engine.process(o));
        return o;
    }

    /**
     * Regression for the "stuck at $78" problem: one off-market trade used to anchor the price band,
     * so real prices were refused. The band now follows the real-world reference price.
     */
    @Test
    void priceBandFollowsTheReferencePriceNotAnOffMarketLastTrade() {
        Instrument btcWithBand = new Instrument(BTC, new BigDecimal("0.01"), new BigDecimal("0.0001"),
                new com.ome.domain.RiskLimits(null, null, new BigDecimal("10")));
        InstrumentRegistry registry = new InstrumentRegistry(List.of(btcWithBand));
        OrderService withReference = new OrderService(new OrderValidator(registry), new RiskChecker(), sequencers,
                store, repository, new IdGenerator(), new DtoMapper(registry), Clock.systemUTC(), Duration.ofSeconds(1),
                new ReferencePriceService(null, List.of(BTC), Map.of(BTC, new BigDecimal("90000")), Duration.ofSeconds(30),
                        Clock.systemUTC()), null);
        when(sequencers.lastTradePrice(BTC)).thenReturn(CompletableFuture.completedFuture(7_800L)); // last trade $78
        when(sequencers.placeOrder(any())).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            MatchResult r = new MatchingEngine(BTC).process(o);
            store.onProcessed(new OrderCommand.Place(o), r);
            return CompletableFuture.completedFuture(r);
        });

        var realPrice = withReference.placeOrder("alice", new PlaceOrderRequest(BTC, Side.BUY, OrderType.LIMIT, null,
                new BigDecimal("90500"), new BigDecimal("0.1")));
        assertThat(realPrice.order().status()).isEqualTo(OrderStatus.NEW); // accepted: within ±10% of 90,000

        assertThatThrownBy(() -> withReference.placeOrder("alice", new PlaceOrderRequest(BTC, Side.BUY, OrderType.LIMIT,
                null, new BigDecimal("78"), new BigDecimal("0.1"))))
                .isInstanceOfSatisfying(OrderRejectedException.class, e -> assertThat(e.errors().getFirst().message())
                        .contains("away from the reference price 90000"));
    }

    @Test
    void stuckEngineTimesOutInsteadOfHangingTheRequest() {
        when(sequencers.lastTradePrice(BTC)).thenReturn(new CompletableFuture<>()); // never completes

        long started = System.nanoTime();
        assertThatThrownBy(() -> service.placeOrder("alice", buy()))
                .isInstanceOf(EngineTimeoutException.class)
                .hasMessageContaining(BTC);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void interruptedRequestStopsWaitingAndKeepsTheInterruptFlag() {
        when(sequencers.lastTradePrice(BTC)).thenReturn(new CompletableFuture<>());
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> service.placeOrder("alice", buy())).isInstanceOf(EngineTimeoutException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted(); // clear for other tests
        }
    }

    @Test
    void engineFailuresAreUnwrapped() {
        when(sequencers.lastTradePrice(BTC)).thenReturn(CompletableFuture.failedFuture(new IllegalArgumentException("bad")));
        assertThatThrownBy(() -> service.placeOrder("alice", buy()))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("bad");

        when(sequencers.lastTradePrice(BTC)).thenReturn(CompletableFuture.failedFuture(new Exception("checked")));
        assertThatThrownBy(() -> service.placeOrder("alice", buy()))
                .isInstanceOf(IllegalStateException.class).hasRootCauseMessage("checked");
    }

    @Test
    void engineLevelRejectionBecomesAValidationError() {
        when(sequencers.lastTradePrice(BTC)).thenReturn(CompletableFuture.completedFuture(null));
        when(sequencers.placeOrder(any())).thenReturn(CompletableFuture.completedFuture(new MatchResult(List.of(
                new OrderRejectedEvent(1, "alice", BTC, RejectReason.DUPLICATE_ORDER_ID, 0)))));

        assertThatThrownBy(() -> service.placeOrder("alice", buy()))
                .isInstanceOf(OrderRejectedException.class)
                .hasMessageContaining("order");
    }

    /**
     * Regression (found by ConcurrentTradingIntegrationTest): the response must describe the order
     * as of its own command, even if later commands already filled it further in the shared store.
     */
    @Test
    void placeResponseIsConsistentWithItsOwnTradesEvenIfTheOrderFilledFurtherMeanwhile() {
        when(sequencers.lastTradePrice(BTC)).thenReturn(CompletableFuture.completedFuture(null));
        when(sequencers.placeOrder(any())).thenAnswer(inv -> {
            Order placed = inv.getArgument(0);
            MatchingEngine engine = new MatchingEngine(BTC);
            MatchResult ownResult = engine.process(placed);                  // rests, no trades
            store.onProcessed(new OrderCommand.Place(placed), ownResult);
            Order later = Order.limit(99, "bob", BTC, Side.SELL, 5_000_000, 4_000, 0L);
            store.onProcessed(new OrderCommand.Place(later), engine.process(later)); // a later fill
            return CompletableFuture.completedFuture(ownResult);
        });

        var response = service.placeOrder("alice", buy());

        assertThat(response.trades()).isEmpty();
        assertThat(response.order().status()).isEqualTo(OrderStatus.NEW);
        assertThat(response.order().filledQuantity()).isEqualByComparingTo("0");
        // ...while the store (and GET / WebSocket) already show the later fill:
        assertThat(service.getOrder("alice", response.order().orderId()).filledQuantity()).isEqualByComparingTo("0.4");
    }

    @Test
    void fillRacingACancelReportsTheOrderAsNotCancellable() {
        Order resting = restInStore(7);
        // Between our status check and the cancel reaching the engine, the order filled.
        when(sequencers.cancelOrder(anyString(), anyLong())).thenAnswer(inv -> {
            MatchingEngine engine = new MatchingEngine(BTC);
            Order copy = Order.limit(7, "alice", BTC, Side.BUY, 5_000_000, 10_000, 0L);
            engine.process(copy);
            Order seller = Order.limit(8, "bob", BTC, Side.SELL, 5_000_000, 10_000, 0L);
            store.onProcessed(new OrderCommand.Place(seller), engine.process(seller)); // fills order 7 in the store
            return CompletableFuture.completedFuture(new MatchResult(List.of(
                    new CancelRejectedEvent(resting.orderId(), BTC, RejectReason.UNKNOWN_ORDER, 0))));
        });

        assertThatThrownBy(() -> service.cancelOrder("alice", 7))
                .isInstanceOfSatisfying(OrderNotCancellableException.class,
                        e -> assertThat(e.status()).isEqualTo(OrderStatus.FILLED));
    }
}
