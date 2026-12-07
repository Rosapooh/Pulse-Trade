package com.ome.store;

import com.ome.engine.MatchingEngine;
import com.ome.engine.model.Order;
import com.ome.engine.model.Side;
import com.ome.engine.model.Trade;
import com.ome.engine.util.IdGenerator;
import com.ome.sequencer.OrderCommand;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TradeStoreTest {

    private final MatchingEngine engine = new MatchingEngine("BTC-USD", new IdGenerator(), () -> 0L);
    private long nextId = 1;

    /** Rests a sell and crosses it with a buy: exactly one trade. */
    private void trade(TradeStore store) {
        for (Side side : new Side[]{Side.SELL, Side.BUY}) {
            Order o = Order.limit(nextId++, "acc", "BTC-USD", side, 100, 1, 0L);
            store.onProcessed(new OrderCommand.Place(o), engine.process(o));
        }
    }

    @Test
    void keepsNewestFirstAndEvictsOldest() {
        TradeStore store = new TradeStore(3);
        for (int i = 0; i < 5; i++) {
            trade(store);
        }

        assertThat(store.recent("BTC-USD", 10)).extracting(Trade::tradeId).containsExactly(5L, 4L, 3L);
        assertThat(store.recent("BTC-USD", 2)).extracting(Trade::tradeId).containsExactly(5L, 4L);
    }

    @Test
    void unknownSymbolHasNoTrades() {
        assertThat(new TradeStore(10).recent("ETH-USD", 10)).isEmpty();
    }

    @Test
    void rejectsInvalidCapacity() {
        assertThatThrownBy(() -> new TradeStore(0)).isInstanceOf(IllegalArgumentException.class);
    }
}
