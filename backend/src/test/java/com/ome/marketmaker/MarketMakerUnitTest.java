package com.ome.marketmaker;

import com.ome.api.dto.PlaceOrderRequest;
import com.ome.config.MarketDataConfig;
import com.ome.config.OmeProperties;
import com.ome.domain.Instrument;
import com.ome.domain.InstrumentRegistry;
import com.ome.exception.OrderNotCancellableException;
import com.ome.exception.OrderRejectedException;
import com.ome.exception.ErrorCode;
import com.ome.exception.ValidationError;
import com.ome.engine.model.OrderStatus;
import com.ome.marketdata.ReferencePriceService;
import com.ome.service.OrderService;
import com.ome.store.OrderStore;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The market maker's decisions and failure handling, with the order service mocked. */
class MarketMakerUnitTest {

    private static final String BTC = "BTC-USD";
    private static final String ETH = "ETH-USD";

    private final InstrumentRegistry instruments = new InstrumentRegistry(List.of(
            new Instrument(BTC, new BigDecimal("0.01"), new BigDecimal("0.0001")),
            new Instrument(ETH, new BigDecimal("0.01"), new BigDecimal("0.001"))));
    private final OrderService orders = mock(OrderService.class);
    private final OrderStore store = new OrderStore();

    private MarketMaker maker(Map<String, BigDecimal> references, Map<String, BigDecimal> sizes) {
        ReferencePriceService prices = new ReferencePriceService(null, instruments.symbols(), references,
                Duration.ofSeconds(30), Clock.systemUTC());
        return new MarketMaker(new MarketMaker.Settings("mm", 2, new BigDecimal("2"), new BigDecimal("3"), sizes),
                instruments, prices, orders, store);
    }

    @Test
    void quotesEveryInstrumentThatHasAReferenceAndASize() {
        maker(Map.of(BTC, new BigDecimal("50000"), ETH, new BigDecimal("3000")),
                Map.of(BTC, new BigDecimal("0.05"), ETH, new BigDecimal("0.5"))).quoteAll();

        // 2 levels × 2 sides per instrument, all under the market maker's account
        verify(orders, times(4)).placeOrder(eq("mm"), org.mockito.ArgumentMatchers.argThat(r -> r.symbol().equals(BTC)));
        verify(orders, times(4)).placeOrder(eq("mm"), org.mockito.ArgumentMatchers.argThat(r -> r.symbol().equals(ETH)));
    }

    @Test
    void skipsInstrumentsWithoutAReferenceOrSizeOrThatAreHalted() {
        maker(Map.of(BTC, new BigDecimal("50000")), Map.of(ETH, new BigDecimal("0.5"))).quoteAll();
        verify(orders, never()).placeOrder(any(), any()); // BTC: no size; ETH: no reference

        instruments.halt(BTC);
        maker(Map.of(BTC, new BigDecimal("50000")), Map.of(BTC, new BigDecimal("0.05"))).quoteAll();
        verify(orders, never()).placeOrder(any(), any()); // halted: no new quotes
    }

    @Test
    void aRejectedQuoteOrFailedCancelDoesNotStopTheCycle() {
        when(orders.placeOrder(eq("mm"), any())).thenThrow(new OrderRejectedException(OrderRejectedException.Stage.RISK,
                List.of(new ValidationError("price", ErrorCode.PRICE_OUTSIDE_BAND, "too far"))));
        when(orders.cancelOrder(eq("mm"), anyLong())).thenThrow(new OrderNotCancellableException(1, OrderStatus.FILLED));

        maker(Map.of(BTC, new BigDecimal("50000")), Map.of(BTC, new BigDecimal("0.05"))).quoteAll();

        verify(orders, times(4)).placeOrder(eq("mm"), any(PlaceOrderRequest.class)); // tried all, despite failures
    }

    @Test
    void oneInstrumentFailingDoesNotStopTheOthers() {
        when(orders.placeOrder(eq("mm"), any())).thenAnswer(inv -> {
            PlaceOrderRequest r = inv.getArgument(1);
            if (r.symbol().equals(BTC)) {
                throw new IllegalStateException("engine exploded");
            }
            return null;
        });

        maker(Map.of(BTC, new BigDecimal("50000"), ETH, new BigDecimal("3000")),
                Map.of(BTC, new BigDecimal("0.05"), ETH, new BigDecimal("0.5"))).quoteAll();

        verify(orders, times(4)).placeOrder(eq("mm"), org.mockito.ArgumentMatchers.argThat(r -> r.symbol().equals(ETH)));
    }

    @Test
    void startAndStopAreIdempotent() {
        MarketMaker mm = maker(Map.of(), Map.of());
        mm.start(Duration.ofHours(1));
        mm.start(Duration.ofHours(1)); // second start is a no-op
        mm.stop();
        mm.stop();
    }

    @Test
    void unknownPriceProviderIsAConfigurationError() {
        OmeProperties props = new OmeProperties(List.of(new OmeProperties.InstrumentConfig(BTC, new BigDecimal("0.01"),
                new BigDecimal("0.0001"), null, null, null, null, null)), null, null, null,
                new OmeProperties.ReferencePrices("bloomberg", null, null, null, null), null, null,
                new OmeProperties.Security(new OmeProperties.Jwt("x".repeat(32), null), null), null);

        assertThatThrownBy(() -> new MarketDataConfig().referencePriceService(props, instruments, null, null, Clock.systemUTC()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("bloomberg");
    }

    @Test
    void configurationDefaultsAreSensible() {
        OmeProperties props = new OmeProperties(List.of(), null, null, null, null, null, null,
                new OmeProperties.Security(new OmeProperties.Jwt("x".repeat(32), null), null), null);

        assertThat(props.referencePrices().provider()).isEqualTo("coinbase");
        assertThat(props.referencePrices().url()).isEqualTo("https://api.exchange.coinbase.com");
        assertThat(props.referencePrices().refreshInterval()).isEqualTo(Duration.ofSeconds(2));
        assertThat(props.referencePrices().staleAfter()).isEqualTo(Duration.ofSeconds(30));
        assertThat(props.marketMaker().enabled()).isTrue();
        assertThat(props.marketMaker().account()).isEqualTo("market-maker");
        assertThat(props.marketMaker().levels()).isEqualTo(5);
        assertThat(props.marketMaker().spreadBps()).isEqualByComparingTo("2");
        assertThat(props.engine().queueCapacity()).isEqualTo(10_000);
        assertThat(props.engine().requestTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(props.persistence().snapshotInterval()).isEqualTo(10_000L);
        assertThat(props.persistence().projectionBatchSize()).isEqualTo(500);
        assertThat(props.marketData().recentTrades()).isEqualTo(1_000);
        assertThat(props.cors().allowedOrigins()).isEmpty();
        assertThat(props.security().users()).isEmpty();
        assertThat(props.security().jwt().ttl()).isEqualTo(Duration.ofHours(1));
        assertThat(props.accounts().enabled()).isTrue();
        assertThat(props.accounts().startingBalances()).isEmpty();            // accounts are funded by deposits
        assertThat(props.accounts().maxDepositUsd()).isEqualByComparingTo("1000000");
        assertThat(props.accounts().unlimited()).isEmpty();
    }
}
