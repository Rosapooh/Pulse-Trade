package com.ome.recovery;

import com.ome.OmeApplication;
import com.ome.account.AccountService;
import com.ome.api.dto.OrderBookResponse;
import com.ome.api.dto.OrderResponse;
import com.ome.api.dto.PlaceOrderRequest;
import com.ome.api.dto.PlaceOrderResponse;
import com.ome.api.dto.TradeResponse;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.persistence.SnapshotRepository;
import com.ome.service.MarketDataService;
import com.ome.service.OrderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real restarts: run the whole application, trade, shut it down, start a <b>new</b> application
 * on the same database, and check that everything came back exactly and trading continues
 * correctly.
 */
@Timeout(120)
class RecoveryIntegrationTest {

    private static final String BTC = "BTC-USD";
    private static final String ETH = "ETH-USD";
    private static final long NO_SNAPSHOTS = 1_000_000_000L;

    private final String dbUrl = "jdbc:h2:mem:recovery-" + UUID.randomUUID()
            + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1";
    private final List<ConfigurableApplicationContext> contexts = new ArrayList<>();

    @AfterEach
    void closeAll() {
        contexts.forEach(ConfigurableApplicationContext::close);
    }

    private ConfigurableApplicationContext start(long snapshotInterval) {
        // Command-line args have the highest precedence, so both runs share this exact database.
        ConfigurableApplicationContext ctx = new SpringApplicationBuilder(OmeApplication.class).run(
                "--spring.datasource.url=" + dbUrl,
                "--server.port=0",
                "--spring.main.banner-mode=off",
                "--ome.persistence.snapshot-interval=" + snapshotInterval);
        contexts.add(ctx);
        return ctx;
    }

    private static PlaceOrderResponse limit(ConfigurableApplicationContext ctx, String account, String symbol,
                                            Side side, String price, String qty) {
        return ctx.getBean(OrderService.class).placeOrder(account,
                new PlaceOrderRequest(symbol, side, OrderType.LIMIT, null, new BigDecimal(price), new BigDecimal(qty)));
    }

    /** Everything a client can observe, captured for before/after comparison. */
    private record Observable(OrderBookResponse btcBook, OrderBookResponse ethBook,
                              List<OrderResponse> aliceOpen, List<OrderResponse> bobOpen,
                              List<OrderResponse> aliceAll, List<OrderResponse> bobAll,
                              List<TradeResponse> btcTrades, List<TradeResponse> ethTrades) {
    }

    private static Observable observe(ConfigurableApplicationContext ctx) {
        OrderService orders = ctx.getBean(OrderService.class);
        MarketDataService md = ctx.getBean(MarketDataService.class);
        return new Observable(md.orderBook(BTC, 100), md.orderBook(ETH, 100),
                orders.listOrders("alice", true, null, 500), orders.listOrders("bob", true, null, 500),
                orders.listOrders("alice", false, null, 500), orders.listOrders("bob", false, null, 500),
                md.recentTrades(BTC, 100), md.recentTrades(ETH, 100));
    }

    private record Ids(long bid1, long bid2, long cancelled, long maxOrderId) {
    }

    /** A mix of resting, partially filled, filled, cancelled and market orders on two symbols. */
    private static Ids tradeSomething(ConfigurableApplicationContext ctx) {
        OrderService orders = ctx.getBean(OrderService.class);
        limit(ctx, "alice", BTC, Side.SELL, "50000", "1");                                 // 1: rests
        limit(ctx, "alice", BTC, Side.SELL, "50010", "2");                                 // 2: rests
        limit(ctx, "bob", BTC, Side.BUY, "50000", "0.4");                                  // 3: partial fill of #1
        long bid1 = limit(ctx, "bob", BTC, Side.BUY, "49990", "0.5").order().orderId();    // 4: rests
        long bid2 = limit(ctx, "bob", BTC, Side.BUY, "49990", "0.5").order().orderId();    // 5: rests behind #4
        long cancelled = limit(ctx, "alice", BTC, Side.BUY, "49000", "0.3").order().orderId(); // 6
        orders.cancelOrder("alice", cancelled);                                            // 7
        PlaceOrderResponse market = orders.placeOrder("alice",                             // 8: hits #4 partially
                new PlaceOrderRequest(BTC, Side.SELL, OrderType.MARKET, null, null, new BigDecimal("0.1")));
        limit(ctx, "alice", ETH, Side.SELL, "3000", "1");
        return new Ids(bid1, bid2, cancelled, market.order().orderId() + 1);
    }

    // ---------------------------------------------------------------- tests

    @Test
    void fullJournalReplayRestoresEverythingExactly() {
        ConfigurableApplicationContext first = start(NO_SNAPSHOTS);
        Ids ids = tradeSomething(first);
        Observable before = observe(first);
        first.close();

        ConfigurableApplicationContext second = start(NO_SNAPSHOTS);

        assertThat(observe(second)).isEqualTo(before);
        assertThat(second.getBean(RecoveryService.class).lastResults())
                .filteredOn(r -> r.symbol().equals(BTC)).singleElement()
                .satisfies(r -> {
                    assertThat(r.snapshotSequence()).isZero();
                    assertThat(r.replayed()).isEqualTo(8);
                });
        assertTradingContinuesCorrectly(second, ids, before);
    }

    @Test
    void snapshotPlusJournalTailRestoresEverythingExactly() {
        ConfigurableApplicationContext first = start(3); // snapshot every 3 commands
        Ids ids = tradeSomething(first);
        Observable before = observe(first);
        first.close();

        ConfigurableApplicationContext second = start(3);
        assertThat(second.getBean(SnapshotRepository.class).count(BTC)).isPositive();

        assertThat(observe(second)).isEqualTo(before);
        assertThat(second.getBean(RecoveryService.class).lastResults())
                .filteredOn(r -> r.symbol().equals(BTC)).singleElement()
                .satisfies(r -> {
                    assertThat(r.snapshotSequence()).isPositive();
                    assertThat(r.replayed()).isLessThan(8);           // only the tail was replayed
                    assertThat(r.finalSequence()).isEqualTo(8);
                });
        assertTradingContinuesCorrectly(second, ids, before);
    }

    @Test
    void lostHistoryRowsAreRebuiltFromTheJournal() {
        ConfigurableApplicationContext first = start(NO_SNAPSHOTS);
        Ids ids = tradeSomething(first);
        Observable before = observe(first);
        first.close();

        // Simulate a crash before the asynchronous history writer caught up. The in-memory
        // database outlives the closed context (DB_CLOSE_DELAY=-1); its pool does not.
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(dbUrl, "sa", ""));
        jdbc.update("DELETE FROM trades");
        jdbc.update("DELETE FROM orders");

        ConfigurableApplicationContext second = start(NO_SNAPSHOTS);

        assertThat(observe(second)).isEqualTo(before);
        assertThat(second.getBean(OrderService.class).getOrder("alice", ids.cancelled()).status())
                .isEqualTo(OrderStatus.CANCELLED);
        assertThat(second.getBean(JdbcTemplate.class).queryForObject("SELECT COUNT(*) FROM trades", Long.class))
                .isEqualTo(2L);
    }

    @Test
    void balancesAndHeldFundsSurviveARestart() {
        ConfigurableApplicationContext first = start(3);
        first.getBean(com.ome.account.DepositService.class).deposit("alice", "USD", new java.math.BigDecimal("1234.56"));
        tradeSomething(first);
        first.getBean(com.ome.account.DepositService.class).deposit("carol", "ETH", new java.math.BigDecimal("2"));
        AccountService accounts = first.getBean(AccountService.class);
        var aliceBefore = accounts.account("alice");
        var bobBefore = accounts.account("bob");
        var carolBefore = accounts.account("carol");
        first.close();

        ConfigurableApplicationContext second = start(3);
        AccountService recovered = second.getBean(AccountService.class);

        assertThat(recovered.account("alice")).isEqualTo(aliceBefore);
        assertThat(recovered.account("bob")).isEqualTo(bobBefore);
        assertThat(recovered.account("carol")).isEqualTo(carolBefore);              // a deposit-only account
        // and the held funds of bob's two resting bids are still held
        assertThat(recovered.account("bob").balances()).anySatisfy(b -> {
            assertThat(b.asset()).isEqualTo("USD");
            assertThat(b.held()).isPositive();
        });
    }

    @Test
    void closedOrdersFromBeforeTheRestartAreServedFromTheDatabase() {
        ConfigurableApplicationContext first = start(3);
        Ids ids = tradeSomething(first);
        first.close();

        ConfigurableApplicationContext second = start(3);
        OrderService orders = second.getBean(OrderService.class);

        // With snapshots, the cancelled order is no longer in memory, only in the orders table.
        assertThat(orders.getOrder("alice", ids.cancelled()).status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(orders.listOrders("alice", false, BTC, 50)).extracting(OrderResponse::orderId).contains(ids.cancelled());
        assertThat(orders.listOrders("alice", true, BTC, 50)).extracting(OrderResponse::orderId).doesNotContain(ids.cancelled());
    }

    private static void assertTradingContinuesCorrectly(ConfigurableApplicationContext ctx, Ids ids, Observable before) {
        long lastTradeId = before.btcTrades().getFirst().tradeId();

        // Sells into the two resting 49,990 bids: the older one (partially filled before) goes first.
        PlaceOrderResponse r = limit(ctx, "alice", BTC, Side.SELL, "49990", "0.5");

        assertThat(r.order().orderId()).isGreaterThanOrEqualTo(ids.maxOrderId()); // no id reuse
        assertThat(r.trades()).extracting(TradeResponse::quantity)
                .containsExactly(new BigDecimal("0.4"), new BigDecimal("0.1"));
        assertThat(r.trades()).extracting(TradeResponse::tradeId).containsExactly(lastTradeId + 1, lastTradeId + 2);

        OrderService orders = ctx.getBean(OrderService.class);
        assertThat(orders.getOrder("bob", ids.bid1()).status()).isEqualTo(OrderStatus.FILLED);
        assertThat(orders.getOrder("bob", ids.bid2()).remainingQuantity()).isEqualByComparingTo("0.4");
        assertThat(ctx.getBean(MarketDataService.class).orderBook(BTC, 1).sequence())
                .isEqualTo(before.btcBook().sequence() + 1);
    }
}
