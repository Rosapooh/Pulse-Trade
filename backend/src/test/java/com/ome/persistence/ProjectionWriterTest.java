package com.ome.persistence;

import com.ome.engine.MatchResult;
import com.ome.engine.MatchingEngine;
import com.ome.engine.model.Order;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.Side;
import com.ome.engine.model.Trade;
import com.ome.engine.util.IdGenerator;
import com.ome.sequencer.OrderCommand;
import com.ome.store.OrderStore;
import com.ome.store.OrderView;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** The writer runs on its own thread, so these tests commit for real and clean up the tables. */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Timeout(30)
class ProjectionWriterTest {

    private static final String BTC = "BTC-USD";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager txManager;

    private final MatchingEngine engine = new MatchingEngine(BTC, new IdGenerator(), () -> 1_700_000_000_000L);
    private final OrderStore store = new OrderStore();
    private OrderRepository orders;
    private TradeRepository trades;
    private final List<ProjectionWriter> writers = new ArrayList<>();
    private final List<MatchResult> results = new ArrayList<>();
    private final List<OrderCommand> commands = new ArrayList<>();

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM trades");
        jdbc.update("DELETE FROM orders");
        orders = new OrderRepository(jdbc);
        trades = new TradeRepository(jdbc);
    }

    @AfterEach
    void tearDown() {
        writers.forEach(w -> w.close(Duration.ofSeconds(5)));
        // Rows were really committed; don't leak them into other tests sharing this cached context.
        jdbc.update("DELETE FROM trades");
        jdbc.update("DELETE FROM orders");
    }

    private ProjectionWriter writer(TradeRepository tradeRepo) {
        ProjectionWriter w = new ProjectionWriter(store, orders, tradeRepo, new TransactionTemplate(txManager), 1_000, 50);
        writers.add(w);
        return w;
    }

    /** Runs an order through engine → store → writer, the same order as in production. */
    private void place(ProjectionWriter w, String account, Side side, long price, long qty, long id) {
        Order o = Order.limit(id, account, BTC, side, price, qty, 0L);
        OrderCommand cmd = new OrderCommand.Place(o);
        MatchResult r = engine.process(o);
        store.onProcessed(cmd, r);
        w.onProcessed(cmd, r);
        commands.add(cmd);
        results.add(r);
    }

    @Test
    void writesLatestOrderStateAndTrades() {
        ProjectionWriter w = writer(trades);
        place(w, "alice", Side.SELL, 100, 10, 1);
        place(w, "alice", Side.SELL, 101, 10, 2);
        place(w, "bob", Side.BUY, 101, 15, 3); // fills 1 fully, 2 partially

        assertThat(w.flush(Duration.ofSeconds(5))).isTrue();

        assertThat(orders.findById(1).orElseThrow().status()).isEqualTo(OrderStatus.FILLED);
        OrderView o2 = orders.findById(2).orElseThrow();
        assertThat(o2.status()).isEqualTo(OrderStatus.PARTIALLY_FILLED);
        assertThat(o2.filledQuantity()).isEqualTo(5);
        assertThat(orders.findById(3).orElseThrow()).isEqualTo(store.find(3).orElseThrow());
        assertThat(trades.recent(BTC, 10)).extracting(Trade::price).containsExactly(101L, 100L);
        assertThat(w.lag()).isZero();
    }

    @Test
    void replayingTheSameEventsIsIdempotent() {
        ProjectionWriter w = writer(trades);
        place(w, "alice", Side.SELL, 100, 10, 1);
        place(w, "bob", Side.BUY, 100, 4, 2);
        w.flush(Duration.ofSeconds(5));

        for (int i = 0; i < results.size(); i++) {
            w.onProcessed(commands.get(i), results.get(i)); // as recovery would
        }
        w.flush(Duration.ofSeconds(5));

        assertThat(orders.count()).isEqualTo(2);
        assertThat(trades.count()).isEqualTo(1);
        assertThat(orders.findById(1).orElseThrow().filledQuantity()).isEqualTo(4);
    }

    @Test
    void databaseFailuresAreRetriedUntilTheWriteSucceeds() {
        AtomicInteger failuresLeft = new AtomicInteger(2);
        TradeRepository flaky = new TradeRepository(jdbc) {
            @Override
            public void insertMissing(Collection<Trade> t) {
                if (failuresLeft.getAndDecrement() > 0) {
                    throw new DataAccessResourceFailureException("database down");
                }
                super.insertMissing(t);
            }
        };
        ProjectionWriter w = writer(flaky);
        place(w, "alice", Side.SELL, 100, 1, 1);
        place(w, "bob", Side.BUY, 100, 1, 2);

        assertThat(w.flush(Duration.ofSeconds(10))).isTrue();
        assertThat(failuresLeft.get()).isNegative(); // it really did fail first
        assertThat(trades.count()).isEqualTo(1);
        assertThat(orders.count()).isEqualTo(2);
    }
}
