package com.ome.persistence;

import com.ome.api.dto.PlaceOrderRequest;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.recovery.SnapshotService;
import com.ome.service.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The same schema and SQL against real PostgreSQL 16 (the production database).
 * Skipped automatically when Docker is not available.
 */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class PostgresIntegrationTest {

    @Container
    @ServiceConnection // overrides spring.datasource.* with the container's connection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private OrderService orders;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ProjectionWriter projection;
    @Autowired
    private SnapshotService snapshots;
    @Autowired
    private SnapshotRepository snapshotRepository;
    @Autowired
    private JdbcCommandJournal journal;
    @Autowired
    private OrderRepository orderRepository;
    @Autowired
    private TradeRepository tradeRepository;

    @Test
    void runsOnPostgresql() {
        assertThat(jdbc.queryForObject("SELECT version()", String.class)).startsWith("PostgreSQL 16");
    }

    @Test
    void journalHistoryAndSnapshotsWorkOnPostgresql() {
        long sell = orders.placeOrder("alice", new PlaceOrderRequest("BTC-USD", Side.SELL, OrderType.LIMIT, null,
                new BigDecimal("50000"), new BigDecimal("1"))).order().orderId();
        orders.placeOrder("bob", new PlaceOrderRequest("BTC-USD", Side.BUY, OrderType.LIMIT, null,
                new BigDecimal("50000"), new BigDecimal("0.25")));

        // write-ahead journal
        assertThat(journal.lastSequence("BTC-USD")).isGreaterThanOrEqualTo(2);
        assertThat(journal.maxOrderId()).isGreaterThanOrEqualTo(sell);

        // asynchronous history (UPDATE-then-INSERT upserts, TIMESTAMPTZ round trip)
        assertThat(projection.flush(Duration.ofSeconds(10))).isTrue();
        assertThat(orderRepository.findById(sell).orElseThrow().status()).isEqualTo(OrderStatus.PARTIALLY_FILLED);
        assertThat(tradeRepository.recent("BTC-USD", 10)).isNotEmpty();

        // snapshot JSON (TEXT) and pruning subquery
        snapshots.snapshot("BTC-USD").join();
        snapshots.snapshot("BTC-USD").join();
        assertThat(snapshotRepository.latest("BTC-USD")).isPresent();
    }
}
