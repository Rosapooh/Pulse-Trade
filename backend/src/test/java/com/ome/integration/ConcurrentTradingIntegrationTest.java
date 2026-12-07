package com.ome.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ome.OmeApplication;
import com.ome.engine.book.LevelView;
import com.ome.engine.book.OrderBookSnapshot;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;
import com.ome.engine.model.Trade;
import com.ome.persistence.OrderRepository;
import com.ome.persistence.ProjectionWriter;
import com.ome.persistence.TradeRepository;
import com.ome.sequencer.SequencerManager;
import com.ome.store.OrderStore;
import com.ome.store.OrderView;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Many traders hit the real HTTP server at the same time; afterwards the resulting state is
 * audited for every invariant an exchange must keep, then the server is restarted and the state
 * must come back identical. Catches races that single-threaded tests cannot.
 */
@Timeout(180)
class ConcurrentTradingIntegrationTest {

    private static final String BTC = "BTC-USD";
    private static final int TRADERS = 16;
    private static final int ACTIONS_PER_TRADER = 150;
    private static final String[][] USERS = {{"alice", "alice123"}, {"bob", "bob123"}};

    private final String dbUrl = "jdbc:h2:mem:concurrent-" + UUID.randomUUID()
            + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1";
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final List<ConfigurableApplicationContext> contexts = new ArrayList<>();

    @AfterEach
    void close() {
        contexts.forEach(ConfigurableApplicationContext::close);
    }

    private ConfigurableApplicationContext start() {
        ConfigurableApplicationContext ctx = new SpringApplicationBuilder(OmeApplication.class).run(
                "--spring.datasource.url=" + dbUrl, "--server.port=0", "--spring.main.banner-mode=off",
                "--ome.persistence.snapshot-interval=500", "--logging.level.com.ome=WARN");
        contexts.add(ctx);
        return ctx;
    }

    @Test
    void concurrentTradingKeepsEveryInvariantAndSurvivesRestart() throws Exception {
        ConfigurableApplicationContext ctx = start();
        String base = "http://localhost:" + ((WebServerApplicationContext) ctx).getWebServer().getPort();
        String[] tokens = {token(base, USERS[0]), token(base, USERS[1])};

        List<String> unexpected = new CopyOnWriteArrayList<>();
        Map<Integer, Integer> statusCounts = new ConcurrentHashMap<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> traders = new ArrayList<>();
            for (int t = 0; t < TRADERS; t++) {
                int trader = t;
                traders.add(pool.submit(() -> trade(base, tokens[trader % 2], new Random(1_000 + trader), unexpected, statusCounts)));
            }
            for (Future<?> f : traders) {
                f.get();
            }
        }

        assertThat(unexpected).as("unexpected HTTP responses").isEmpty();
        assertThat(statusCounts.getOrDefault(201, 0)).isGreaterThan(TRADERS * ACTIONS_PER_TRADER / 2);

        State before = audit(ctx);
        assertThat(before.trades()).as("the flow should produce plenty of matching").hasSizeGreaterThan(100);

        ctx.close();
        ConfigurableApplicationContext restarted = start();
        assertThat(audit(restarted)).isEqualTo(before);
    }

    // ---------------------------------------------------------------- the traders

    /** A random mix: resting limits, IOC limits, market orders and cancels of earlier orders. */
    private void trade(String base, String token, Random rnd, List<String> unexpected, Map<Integer, Integer> counts) {
        List<Long> myOrders = new ArrayList<>();
        for (int i = 0; i < ACTIONS_PER_TRADER; i++) {
            try {
                int roll = rnd.nextInt(100);
                HttpResponse<String> res;
                if (roll < 10 && !myOrders.isEmpty()) {
                    long id = myOrders.remove(rnd.nextInt(myOrders.size()));
                    res = send(HttpRequest.newBuilder(URI.create(base + "/api/orders/" + id)).DELETE(), token);
                    expect(res, unexpected, 200, 409); // 409: it filled first
                } else {
                    Side side = rnd.nextBoolean() ? Side.BUY : Side.SELL;
                    String qty = "0." + String.format("%02d", 1 + rnd.nextInt(50));
                    String body;
                    if (roll < 20) {
                        body = order(side, OrderType.MARKET, TimeInForce.IOC, null, qty);
                    } else {
                        TimeInForce tif = roll < 30 ? TimeInForce.IOC : TimeInForce.GTC;
                        body = order(side, OrderType.LIMIT, tif, String.valueOf(49_990 + rnd.nextInt(21)), qty);
                    }
                    res = send(HttpRequest.newBuilder(URI.create(base + "/api/orders"))
                            .POST(HttpRequest.BodyPublishers.ofString(body)).header("Content-Type", "application/json"), token);
                    if (expect(res, unexpected, 201)) {
                        JsonNode placed = json.readTree(res.body());
                        myOrders.add(placed.at("/order/orderId").asLong());
                        checkResponseIsSelfConsistent(placed, unexpected);
                    }
                }
                counts.merge(res.statusCode(), 1, Integer::sum);
            } catch (Exception e) {
                unexpected.add("exception: " + e);
            }
        }
    }

    /** The trades returned with an order must add up to that order's filled quantity. */
    private void checkResponseIsSelfConsistent(JsonNode placed, List<String> unexpected) {
        java.math.BigDecimal sum = java.math.BigDecimal.ZERO;
        for (JsonNode t : placed.get("trades")) {
            sum = sum.add(new java.math.BigDecimal(t.get("quantity").asText()));
        }
        java.math.BigDecimal filled = new java.math.BigDecimal(placed.at("/order/filledQuantity").asText());
        if (sum.compareTo(filled) != 0) {
            unexpected.add("order " + placed.at("/order/orderId") + ": trades " + sum + " != filled " + filled);
        }
    }

    private String order(Side side, OrderType type, TimeInForce tif, String price, String qty) {
        return """
                {"symbol":"%s","side":"%s","type":"%s","timeInForce":"%s",%s"quantity":"%s"}"""
                .formatted(BTC, side, type, tif, price == null ? "" : "\"price\":\"" + price + "\",", qty);
    }

    private HttpResponse<String> send(HttpRequest.Builder builder, String token) throws Exception {
        return http.send(builder.header("Authorization", "Bearer " + token).timeout(Duration.ofSeconds(30)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static boolean expect(HttpResponse<String> res, List<String> unexpected, int... allowed) {
        for (int status : allowed) {
            if (res.statusCode() == status) {
                return true;
            }
        }
        unexpected.add(res.statusCode() + " " + res.uri() + " " + res.body());
        return false;
    }

    private String token(String base, String[] user) throws Exception {
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(base + "/api/auth/token"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(user[0], user[1])))
                .header("Content-Type", "application/json").build(), HttpResponse.BodyHandlers.ofString());
        return json.readTree(res.body()).get("accessToken").asText();
    }

    // ---------------------------------------------------------------- the audit

    private record State(OrderBookSnapshot book, List<OrderView> orders, List<Trade> trades, long sequence) {
    }

    /** Checks every invariant and returns the full state for the before/after-restart comparison. */
    private State audit(ConfigurableApplicationContext ctx) {
        SequencerManager sequencers = ctx.getBean(SequencerManager.class);
        OrderStore store = ctx.getBean(OrderStore.class);
        assertThat(ctx.getBean(ProjectionWriter.class).flush(Duration.ofSeconds(30))).isTrue();

        OrderBookSnapshot book = sequencers.snapshot(BTC, Integer.MAX_VALUE).join();
        long sequence = sequencers.sequencer(BTC).processedCount();
        // Like OrderService: memory has current + restored-open orders; older closed ones are in the
        // database (after a snapshot-based restart they are no longer in memory). Memory wins.
        OrderRepository repository = ctx.getBean(OrderRepository.class);
        Map<Long, OrderView> merged = new HashMap<>();
        for (String[] u : USERS) {
            repository.findByAccount(u[0], null, Integer.MAX_VALUE).forEach(v -> merged.put(v.orderId(), v));
            store.findByAccount(u[0], false, null, Integer.MAX_VALUE).forEach(v -> merged.put(v.orderId(), v));
        }
        List<OrderView> orders = merged.values().stream()
                .sorted(Comparator.comparingLong(OrderView::orderId))
                .toList();
        List<Trade> trades = new ArrayList<>(ctx.getBean(TradeRepository.class).recent(BTC, Integer.MAX_VALUE));
        Collections.reverse(trades);
        Map<Long, OrderView> byId = new HashMap<>();
        orders.forEach(o -> byId.put(o.orderId(), o));

        // 1. Every trade: maker and taker exist on opposite sides, price = maker's, taker's limit respected.
        Map<Long, Long> tradedLots = new HashMap<>();
        for (Trade t : trades) {
            OrderView maker = byId.get(t.makerOrderId());
            OrderView taker = byId.get(t.takerOrderId());
            assertThat(maker).as("maker of trade %s", t.tradeId()).isNotNull();
            assertThat(taker).as("taker of trade %s", t.tradeId()).isNotNull();
            assertThat(maker.side()).isEqualTo(taker.side() == Side.BUY ? Side.SELL : Side.BUY);
            assertThat(t.price()).as("trade %s at maker price", t.tradeId()).isEqualTo(maker.price());
            if (taker.type() == OrderType.LIMIT) {
                assertThat(taker.side() == Side.BUY ? t.price() <= taker.price() : t.price() >= taker.price())
                        .as("trade %s respects taker limit", t.tradeId()).isTrue();
            }
            tradedLots.merge(t.makerOrderId(), t.quantity(), Long::sum);
            tradedLots.merge(t.takerOrderId(), t.quantity(), Long::sum);
        }
        // Trade ids are gap-free per symbol.
        assertThat(trades.stream().mapToLong(Trade::tradeId).toArray())
                .containsExactly(java.util.stream.LongStream.rangeClosed(1, trades.size()).toArray());

        // 2. Every order: fills are backed by trades; quantities add up; only GTC limits stay open.
        for (OrderView o : orders) {
            assertThat(o.filledQuantity()).as("order %s fills vs trades", o.orderId())
                    .isEqualTo(tradedLots.getOrDefault(o.orderId(), 0L));
            assertThat(o.filledQuantity()).isBetween(0L, o.quantity());
            if (!o.status().isTerminal()) {
                assertThat(o.type()).isEqualTo(OrderType.LIMIT);
                assertThat(o.timeInForce()).isEqualTo(TimeInForce.GTC);
            }
        }

        // 3. The book is not crossed and holds exactly the remaining quantity of the open orders.
        if (!book.bids().isEmpty() && !book.asks().isEmpty()) {
            assertThat(book.bids().getFirst().price()).isLessThan(book.asks().getFirst().price());
        }
        assertThat(sum(book.bids())).isEqualTo(openRemaining(orders, Side.BUY));
        assertThat(sum(book.asks())).isEqualTo(openRemaining(orders, Side.SELL));

        // 4. One journal row per processed command.
        Long journaled = ctx.getBean(JdbcTemplate.class)
                .queryForObject("SELECT COUNT(*) FROM command_journal WHERE symbol = ?", Long.class, BTC);
        assertThat(journaled).isEqualTo(sequence);

        return new State(book, orders, trades, sequence);
    }

    private static long sum(List<LevelView> levels) {
        return levels.stream().mapToLong(LevelView::quantity).sum();
    }

    private static long openRemaining(List<OrderView> orders, Side side) {
        return orders.stream().filter(o -> o.side() == side && !o.status().isTerminal())
                .mapToLong(OrderView::remainingQuantity).sum();
    }
}
