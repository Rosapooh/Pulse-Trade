package com.ome.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ome.engine.model.CancelReason;
import com.ome.engine.model.Order;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;
import com.ome.engine.model.Trade;
import com.ome.recovery.EngineSnapshot;
import com.ome.sequencer.OrderCommand;
import com.ome.sequencer.SequencedCommand;
import com.ome.store.OrderView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Repositories against the real Flyway schema (H2 in PostgreSQL mode). Each test runs in a
 * transaction that is rolled back afterwards.
 */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class RepositoriesTest {

    @Autowired
    private JdbcTemplate jdbc;

    private JdbcCommandJournal journal;
    private OrderRepository orders;
    private TradeRepository trades;
    private SnapshotRepository snapshots;

    @BeforeEach
    void setUp() {
        // Start from empty tables even if another test committed rows (rolled back after the test).
        for (String table : List.of("command_journal", "orders", "trades", "book_snapshots")) {
            jdbc.update("DELETE FROM " + table);
        }
        journal = new JdbcCommandJournal(jdbc);
        orders = new OrderRepository(jdbc);
        trades = new TradeRepository(jdbc);
        snapshots = new SnapshotRepository(jdbc, new ObjectMapper());
    }

    private static OrderView view(long id, String account, String symbol, OrderStatus status, long filled) {
        return new OrderView(id, account, symbol, Side.BUY, OrderType.LIMIT, TimeInForce.GTC, 5_000_000, 10, filled,
                filled * 5_000_000, status, status == OrderStatus.CANCELLED ? CancelReason.USER_REQUESTED : null,
                1_700_000_000_000L, 1_700_000_000_000L + filled);
    }

    @Nested
    class Journal {

        @Test
        void roundTripsAllCommandKindsInOrder() {
            Order limit = Order.limit(11, "alice", "BTC-USD", Side.BUY, 5_000_025, 5_000, TimeInForce.GTC, 111);
            Order market = Order.market(12, "bob", "BTC-USD", Side.SELL, 2_000, TimeInForce.FOK, 222);
            journal.append(new SequencedCommand(1, 1_001, new OrderCommand.Place(limit)));
            journal.append(new SequencedCommand(2, 1_002, new OrderCommand.Place(market)));
            journal.append(new SequencedCommand(3, 1_003, new OrderCommand.Cancel("BTC-USD", 11)));

            List<SequencedCommand> read = journal.readAfter("BTC-USD", 0, 100);

            assertThat(read).extracting(SequencedCommand::sequence).containsExactly(1L, 2L, 3L);
            assertThat(read).extracting(SequencedCommand::timestamp).containsExactly(1_001L, 1_002L, 1_003L);
            Order l = ((OrderCommand.Place) read.get(0).command()).order();
            assertThat(l.toString()).isEqualTo(limit.toString());
            assertThat(l.timestamp()).isEqualTo(111);
            Order m = ((OrderCommand.Place) read.get(1).command()).order();
            assertThat(m.isMarket()).isTrue();
            assertThat(m.timeInForce()).isEqualTo(TimeInForce.FOK);
            assertThat(read.get(2).command()).isEqualTo(new OrderCommand.Cancel("BTC-USD", 11));
        }

        @Test
        void readsAfterSequenceWithLimitAndPerSymbol() {
            for (long seq = 1; seq <= 5; seq++) {
                journal.append(new SequencedCommand(seq, seq, new OrderCommand.Cancel("BTC-USD", seq)));
            }
            journal.append(new SequencedCommand(1, 1, new OrderCommand.Cancel("ETH-USD", 99)));

            assertThat(journal.readAfter("BTC-USD", 2, 2)).extracting(SequencedCommand::sequence).containsExactly(3L, 4L);
            assertThat(journal.readAfter("ETH-USD", 0, 10)).hasSize(1);
            assertThat(journal.lastSequence("BTC-USD")).isEqualTo(5);
            assertThat(journal.lastSequence("DOGE-USD")).isZero();
        }

        @Test
        void maxOrderIdIgnoresCancels() {
            assertThat(journal.maxOrderId()).isZero();
            journal.append(new SequencedCommand(1, 1, new OrderCommand.Place(Order.limit(40, "a", "BTC-USD", Side.BUY, 1, 1, 0))));
            journal.append(new SequencedCommand(2, 2, new OrderCommand.Cancel("BTC-USD", 999)));

            assertThat(journal.maxOrderId()).isEqualTo(40);
        }

        @Test
        void duplicateSequenceIsRejected() {
            journal.append(new SequencedCommand(1, 1, new OrderCommand.Cancel("BTC-USD", 1)));

            assertThatThrownBy(() -> journal.append(new SequencedCommand(1, 2, new OrderCommand.Cancel("BTC-USD", 2))))
                    .isInstanceOf(DuplicateKeyException.class);
        }
    }

    @Nested
    class Orders {

        @Test
        void upsertInsertsThenUpdatesAndIsIdempotent() {
            orders.upsertAll(List.of(view(1, "alice", "BTC-USD", OrderStatus.NEW, 0)));
            orders.upsertAll(List.of(view(1, "alice", "BTC-USD", OrderStatus.PARTIALLY_FILLED, 4)));
            orders.upsertAll(List.of(view(1, "alice", "BTC-USD", OrderStatus.PARTIALLY_FILLED, 4)));

            assertThat(orders.count()).isEqualTo(1);
            assertThat(orders.findById(1)).contains(view(1, "alice", "BTC-USD", OrderStatus.PARTIALLY_FILLED, 4));
        }

        @Test
        void roundTripsCancelReasonAndTimestamps() {
            OrderView cancelled = view(2, "alice", "BTC-USD", OrderStatus.CANCELLED, 3);
            orders.upsertAll(List.of(cancelled));

            assertThat(orders.findById(2)).contains(cancelled);
            assertThat(orders.findById(404)).isEmpty();
        }

        @Test
        void findByAccountIsNewestFirstWithSymbolFilterAndLimit() {
            orders.upsertAll(List.of(
                    view(1, "alice", "BTC-USD", OrderStatus.FILLED, 10),
                    view(2, "alice", "ETH-USD", OrderStatus.NEW, 0),
                    view(3, "alice", "BTC-USD", OrderStatus.NEW, 0),
                    view(4, "bob", "BTC-USD", OrderStatus.NEW, 0)));

            assertThat(orders.findByAccount("alice", null, 10)).extracting(OrderView::orderId).containsExactly(3L, 2L, 1L);
            assertThat(orders.findByAccount("alice", "BTC-USD", 10)).extracting(OrderView::orderId).containsExactly(3L, 1L);
            assertThat(orders.findByAccount("alice", null, 1)).extracting(OrderView::orderId).containsExactly(3L);
        }
    }

    @Nested
    class Trades {

        private Trade trade(String symbol, long id) {
            return new Trade(id, symbol, 5_000_000 + id, 7, 100 + id, 200 + id, Side.BUY, 1_700_000_000_000L + id);
        }

        @Test
        void insertMissingIsIdempotentAndTradeIdsArePerSymbol() {
            trades.insertMissing(List.of(trade("BTC-USD", 1), trade("BTC-USD", 2), trade("ETH-USD", 1)));
            trades.insertMissing(List.of(trade("BTC-USD", 2), trade("BTC-USD", 3)));

            assertThat(trades.count()).isEqualTo(4);
            assertThat(trades.recent("BTC-USD", 10)).containsExactly(trade("BTC-USD", 3), trade("BTC-USD", 2), trade("BTC-USD", 1));
            assertThat(trades.recent("BTC-USD", 2)).extracting(Trade::tradeId).containsExactly(3L, 2L);
            assertThat(trades.recent("ETH-USD", 10)).containsExactly(trade("ETH-USD", 1));
        }
    }

    @Nested
    class Snapshots {

        @Test
        void savesLoadsLatestAndPrunesOldOnes() {
            for (long seq = 10; seq <= 50; seq += 10) {
                snapshots.save(new EngineSnapshot("BTC-USD", seq, seq / 10, seq * 100,
                        List.of(view(seq, "alice", "BTC-USD", OrderStatus.PARTIALLY_FILLED, 2))), 3);
            }

            EngineSnapshot latest = snapshots.latest("BTC-USD").orElseThrow();
            assertThat(latest.sequence()).isEqualTo(50);
            assertThat(latest.lastTradeId()).isEqualTo(5);
            assertThat(latest.lastTradePrice()).isEqualTo(5_000L);
            assertThat(latest.restingOrders()).containsExactly(view(50, "alice", "BTC-USD", OrderStatus.PARTIALLY_FILLED, 2));
            assertThat(snapshots.count("BTC-USD")).isEqualTo(3);
            assertThat(snapshots.latest("ETH-USD")).isEmpty();
        }

        @Test
        void nullLastTradePriceRoundTrips() {
            snapshots.save(new EngineSnapshot("ETH-USD", 1, 0, null, List.of()), 3);

            assertThat(snapshots.latest("ETH-USD").orElseThrow().lastTradePrice()).isNull();
        }
    }
}
