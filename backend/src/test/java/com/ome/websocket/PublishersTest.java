package com.ome.websocket;

import com.ome.api.dto.OrderBookResponse;
import com.ome.api.dto.OrderResponse;
import com.ome.api.dto.PriceLevelResponse;
import com.ome.api.dto.TradeResponse;
import com.ome.api.mapper.DtoMapper;
import com.ome.domain.Instrument;
import com.ome.domain.InstrumentRegistry;
import com.ome.engine.EngineRegistry;
import com.ome.engine.model.Order;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.Side;
import com.ome.sequencer.SequencerManager;
import com.ome.store.OrderStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** Publishers wired to a real engine + sequencer, with a mocked STOMP broker. */
class PublishersTest {

    private static final String BTC = "BTC-USD";

    private final SimpMessageSendingOperations messaging = mock(SimpMessageSendingOperations.class);
    private final DtoMapper mapper = new DtoMapper(new InstrumentRegistry(List.of(
            new Instrument(BTC, new BigDecimal("0.01"), new BigDecimal("0.0001")))));
    private SequencerManager sequencers;
    private long nextId = 1;

    @BeforeEach
    void setUp() {
        sequencers = new SequencerManager(new EngineRegistry(List.of(BTC), () -> 0L), 100);
        OrderStore store = new OrderStore();
        sequencers.addListener(store); // must run before the user publisher, as in ApiConfig
        sequencers.addListener(new MarketDataPublisher(messaging, sequencers, mapper));
        sequencers.addListener(new UserOrderPublisher(messaging, store, mapper));
    }

    @AfterEach
    void tearDown() {
        sequencers.shutdown(Duration.ofSeconds(5));
    }

    /** price in dollars, qty in BTC. */
    private Order place(String account, Side side, String price, String qty) {
        long ticks = new BigDecimal(price).movePointRight(2).longValueExact();
        long lots = new BigDecimal(qty).movePointRight(4).longValueExact();
        Order o = Order.limit(nextId++, account, BTC, side, ticks, lots, 0L);
        sequencers.placeOrder(o).join(); // listeners have run when this returns
        return o;
    }

    @Test
    void restingOrderPublishesBookDeltaAndOwnerUpdate() {
        place("alice", Side.BUY, "50000", "0.5");

        ArgumentCaptor<OrderBookResponse> book = ArgumentCaptor.forClass(OrderBookResponse.class);
        verify(messaging).convertAndSend(eq("/topic/orderbook.BTC-USD"), book.capture());
        assertThat(book.getValue().sequence()).isEqualTo(1);
        assertThat(book.getValue().bids()).containsExactly(
                new PriceLevelResponse(new BigDecimal("50000"), new BigDecimal("0.5"), 1));
        assertThat(book.getValue().asks()).isEmpty();

        ArgumentCaptor<OrderResponse> update = ArgumentCaptor.forClass(OrderResponse.class);
        verify(messaging).convertAndSendToUser(eq("alice"), eq("/queue/orders"), update.capture());
        assertThat(update.getValue().status()).isEqualTo(OrderStatus.NEW);

        verify(messaging, times(0)).convertAndSend(eq("/topic/trades.BTC-USD"), any(Object.class));
    }

    @Test
    void tradePublishesTradeBookDeltaAndOneUpdatePerOrder() {
        place("alice", Side.SELL, "50000", "1");
        place("alice", Side.SELL, "50001", "1");
        clearInvocations(messaging);

        Order taker = place("bob", Side.BUY, "50001", "1.5"); // sweeps both levels

        // trades
        ArgumentCaptor<TradeResponse> trades = ArgumentCaptor.forClass(TradeResponse.class);
        verify(messaging, times(2)).convertAndSend(eq("/topic/trades.BTC-USD"), trades.capture());
        assertThat(trades.getAllValues()).extracting(TradeResponse::price)
                .containsExactly(new BigDecimal("50000"), new BigDecimal("50001"));
        assertThat(trades.getAllValues()).allMatch(t -> t.takerSide() == Side.BUY);

        // one book delta with both touched ask levels
        ArgumentCaptor<OrderBookResponse> book = ArgumentCaptor.forClass(OrderBookResponse.class);
        verify(messaging).convertAndSend(eq("/topic/orderbook.BTC-USD"), book.capture());
        assertThat(book.getValue().sequence()).isEqualTo(3);
        assertThat(book.getValue().asks()).extracting(PriceLevelResponse::quantity)
                .containsExactly(BigDecimal.ZERO, new BigDecimal("0.5")); // first level removed

        // bob: exactly one update with his final state, even though he had two fills
        ArgumentCaptor<OrderResponse> bobUpdates = ArgumentCaptor.forClass(OrderResponse.class);
        verify(messaging, times(1)).convertAndSendToUser(eq("bob"), eq("/queue/orders"), bobUpdates.capture());
        assertThat(bobUpdates.getValue().orderId()).isEqualTo(taker.orderId());
        assertThat(bobUpdates.getValue().status()).isEqualTo(OrderStatus.FILLED);
        // (1 × 50000 + 0.5 × 50001) / 1.5, rounded to tick scale (2) + 6 digits
        assertThat(bobUpdates.getValue().averagePrice()).isEqualByComparingTo("50000.33333333");

        // alice: one update per maker order
        ArgumentCaptor<OrderResponse> aliceUpdates = ArgumentCaptor.forClass(OrderResponse.class);
        verify(messaging, times(2)).convertAndSendToUser(eq("alice"), eq("/queue/orders"), aliceUpdates.capture());
        assertThat(aliceUpdates.getAllValues()).extracting(OrderResponse::status)
                .containsExactly(OrderStatus.FILLED, OrderStatus.PARTIALLY_FILLED);
    }

    @Test
    void rejectedCancelPublishesNothing() {
        sequencers.cancelOrder(BTC, 999).join();

        verifyNoInteractions(messaging);
    }
}
