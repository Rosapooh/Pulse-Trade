package com.ome.engine;

import com.ome.engine.model.Order;
import com.ome.engine.model.Side;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EngineRegistryTest {

    @Test
    void createsOneEnginePerSymbol() {
        EngineRegistry registry = new EngineRegistry(List.of("BTC-USD", "ETH-USD"));

        assertThat(registry.symbols()).containsExactly("BTC-USD", "ETH-USD");
        assertThat(registry.get("BTC-USD").symbol()).isEqualTo("BTC-USD");
        assertThat(registry.find("DOGE-USD")).isEmpty();
        assertThatThrownBy(() -> registry.get("DOGE-USD")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsDuplicateSymbols() {
        assertThatThrownBy(() -> new EngineRegistry(List.of("BTC-USD", "BTC-USD")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** Per-symbol sequences keep trade ids deterministic on replay, whatever the thread interleaving. */
    @Test
    void tradeIdsArePerSymbol() {
        EngineRegistry registry = new EngineRegistry(List.of("BTC-USD", "ETH-USD"), () -> 0L);
        MatchingEngine btc = registry.get("BTC-USD");
        MatchingEngine eth = registry.get("ETH-USD");

        btc.process(Order.limit(1, "a", "BTC-USD", Side.SELL, 100, 1, 0));
        eth.process(Order.limit(2, "a", "ETH-USD", Side.SELL, 10, 1, 0));
        long t1 = btc.process(Order.limit(3, "b", "BTC-USD", Side.BUY, 100, 1, 0)).trades().get(0).tradeId();
        long t2 = eth.process(Order.limit(4, "b", "ETH-USD", Side.BUY, 10, 1, 0)).trades().get(0).tradeId();

        assertThat(t1).isEqualTo(1);
        assertThat(t2).isEqualTo(1); // independent sequence: identify a trade by (symbol, tradeId)
        assertThat(btc.lastTradeId()).isEqualTo(1);
        assertThat(eth.lastTradeId()).isEqualTo(1);
    }
}
