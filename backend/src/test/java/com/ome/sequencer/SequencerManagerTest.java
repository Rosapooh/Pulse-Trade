package com.ome.sequencer;

import com.ome.engine.EngineRegistry;
import com.ome.engine.MatchResult;
import com.ome.engine.model.Order;
import com.ome.engine.model.Side;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(30)
class SequencerManagerTest {

    private SequencerManager manager;

    @BeforeEach
    void setUp() {
        EngineRegistry registry = new EngineRegistry(List.of("BTC-USD", "ETH-USD"), () -> 0L);
        manager = new SequencerManager(registry, 1_000);
    }

    @AfterEach
    void tearDown() {
        manager.shutdown(Duration.ofSeconds(5));
    }

    @Test
    void routesCommandsToTheirSymbol() {
        manager.placeOrder(Order.limit(1, "a", "BTC-USD", Side.SELL, 100, 1, 0)).join();
        manager.placeOrder(Order.limit(2, "a", "ETH-USD", Side.SELL, 10, 1, 0)).join();

        assertThat(manager.snapshot("BTC-USD", 5).join().asks()).singleElement()
                .satisfies(l -> assertThat(l.price()).isEqualTo(100));
        assertThat(manager.snapshot("ETH-USD", 5).join().asks()).singleElement()
                .satisfies(l -> assertThat(l.price()).isEqualTo(10));
    }

    @Test
    void cancelAndLastTradePriceAreRouted() {
        manager.placeOrder(Order.limit(1, "a", "BTC-USD", Side.SELL, 100, 2, 0)).join();
        manager.placeOrder(Order.limit(2, "b", "BTC-USD", Side.BUY, 100, 1, 0)).join();
        manager.cancelOrder("BTC-USD", 1).join();

        assertThat(manager.lastTradePrice("BTC-USD").join()).isEqualTo(100);
        assertThat(manager.lastTradePrice("ETH-USD").join()).isNull();
        assertThat(manager.snapshot("BTC-USD", 5).join().asks()).isEmpty();
    }

    @Test
    void unknownSymbolIsRejected() {
        CompletableFuture<MatchResult> place = manager.placeOrder(Order.limit(1, "a", "DOGE-USD", Side.BUY, 1, 1, 0));
        CompletableFuture<?> snapshot = manager.snapshot("DOGE-USD", 5);

        for (CompletableFuture<?> f : List.of(place, snapshot)) {
            assertThatThrownBy(f::join).cause()
                    .isInstanceOf(SequencerRejectedException.class)
                    .extracting(e -> ((SequencerRejectedException) e).reason())
                    .isEqualTo(SequencerRejectedException.Reason.UNKNOWN_SYMBOL);
        }
        assertThat(manager.supports("DOGE-USD")).isFalse();
    }

    @Test
    void symbolsRunOnSeparateThreadsAndDoNotBlockEachOther() throws Exception {
        Map<String, String> threadBySymbol = new ConcurrentHashMap<>();
        CountDownLatch releaseBtc = new CountDownLatch(1);
        manager.addListener((cmd, result) -> {
            threadBySymbol.put(cmd.symbol(), Thread.currentThread().getName());
            if (cmd.symbol().equals("BTC-USD")) {
                try {
                    releaseBtc.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });

        CompletableFuture<MatchResult> btc = manager.placeOrder(Order.limit(1, "a", "BTC-USD", Side.BUY, 100, 1, 0));
        // BTC's engine thread is now stuck; ETH must still be processed.
        MatchResult eth = manager.placeOrder(Order.limit(2, "a", "ETH-USD", Side.BUY, 10, 1, 0))
                .get(5, TimeUnit.SECONDS);

        assertThat(eth.events()).isNotEmpty();
        assertThat(btc).isNotDone();

        releaseBtc.countDown();
        btc.get(5, TimeUnit.SECONDS);
        assertThat(threadBySymbol).containsEntry("BTC-USD", "ome-engine-BTC-USD")
                .containsEntry("ETH-USD", "ome-engine-ETH-USD");
    }

    @Test
    void shutdownStopsAllSymbols() {
        assertThat(manager.shutdown(Duration.ofSeconds(5))).isTrue();

        for (String symbol : manager.symbols()) {
            assertThat(manager.sequencer(symbol).isShutdown()).isTrue();
        }
    }
}
