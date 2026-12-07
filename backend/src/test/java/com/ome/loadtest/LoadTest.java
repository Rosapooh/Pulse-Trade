package com.ome.loadtest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

/**
 * HTTP load test against a running server: N concurrent clients place and cancel orders through
 * the real API (auth, validation, journal, engine, read models). Reports throughput, latency
 * percentiles and status codes, then checks the book is not crossed.
 *
 * <pre>
 *   mvn -pl backend -Pload -Dload.args="http://localhost:8080 32 200 ETH-USD"
 *                                       base URL            clients orders/client symbol
 * </pre>
 * Exits with status 1 on any 5xx, transport error or crossed book, so it can gate a pipeline.
 * Uses the dev demo users (alice, bob).
 */
public final class LoadTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final String base;
    private final int clients;
    private final int ordersPerClient;
    private final String symbol;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private final Map<String, ConcurrentLinkedQueue<Long>> latencies = new ConcurrentHashMap<>();
    private final Map<Integer, AtomicLong> statuses = new ConcurrentHashMap<>();
    private final AtomicLong transportErrors = new AtomicLong();
    private final AtomicLong trades = new AtomicLong();

    private LoadTest(String base, int clients, int ordersPerClient, String symbol) {
        this.base = base.replaceAll("/$", "");
        this.clients = clients;
        this.ordersPerClient = ordersPerClient;
        this.symbol = symbol;
    }

    public static void main(String[] args) throws Exception {
        LoadTest test = new LoadTest(
                args.length > 0 ? args[0] : "http://localhost:8080",
                args.length > 1 ? Integer.parseInt(args[1]) : 32,
                args.length > 2 ? Integer.parseInt(args[2]) : 200,
                args.length > 3 ? args[3] : "ETH-USD");
        System.exit(test.run() ? 0 : 1);
    }

    private boolean run() throws Exception {
        String[] tokens = {login("alice", "alice123"), login("bob", "bob123")};
        JsonNode instrument = get("/api/instruments/" + symbol);
        BigDecimal tick = new BigDecimal(instrument.get("tickSize").asText());
        JsonNode lastTrades = get("/api/trades/" + symbol + "?limit=1");
        BigDecimal mid = lastTrades.isEmpty() ? new BigDecimal("3000") : new BigDecimal(lastTrades.get(0).get("price").asText());

        System.out.printf("Load test: %d clients x %d orders on %s around %s (%s)%n", clients, ordersPerClient, symbol, mid, base);
        long started = System.nanoTime();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int c = 0; c < clients; c++) {
                int client = c;
                futures.add(pool.submit(() -> client(tokens[client % 2], new Random(client), mid, tick)));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        }
        double seconds = (System.nanoTime() - started) / 1e9;
        return report(seconds);
    }

    private void client(String token, Random rnd, BigDecimal mid, BigDecimal tick) {
        List<Long> open = new ArrayList<>();
        for (int i = 0; i < ordersPerClient; i++) {
            if (!open.isEmpty() && rnd.nextInt(10) == 0) {
                long id = open.remove(rnd.nextInt(open.size()));
                call("cancel", HttpRequest.newBuilder(URI.create(base + "/api/orders/" + id)).DELETE(), token);
                continue;
            }
            // Within ±0.5% of mid: well inside the ±10% price band, and crossing often.
            BigDecimal offset = mid.multiply(BigDecimal.valueOf(rnd.nextInt(101) - 50, 4));
            BigDecimal price = mid.add(offset).divide(tick, 0, RoundingMode.HALF_UP).multiply(tick).stripTrailingZeros();
            String side = rnd.nextBoolean() ? "BUY" : "SELL";
            String qty = "0." + String.format("%03d", 1 + rnd.nextInt(200));
            String body = """
                    {"symbol":"%s","side":"%s","type":"LIMIT","price":"%s","quantity":"%s"}"""
                    .formatted(symbol, side, price.toPlainString(), qty);
            HttpResponse<String> res = call("place", HttpRequest.newBuilder(URI.create(base + "/api/orders"))
                    .POST(HttpRequest.BodyPublishers.ofString(body)).header("Content-Type", "application/json"), token);
            if (res != null && res.statusCode() == 201) {
                try {
                    JsonNode placed = JSON.readTree(res.body());
                    trades.addAndGet(placed.get("trades").size());
                    if (placed.at("/order/remainingQuantity").asText().matches(".*[1-9].*")) {
                        open.add(placed.at("/order/orderId").asLong());
                    }
                } catch (Exception e) {
                    transportErrors.incrementAndGet();
                }
            }
        }
        // Clean up so repeated runs don't pile up resting orders.
        for (long id : open) {
            call("cancel", HttpRequest.newBuilder(URI.create(base + "/api/orders/" + id)).DELETE(), token);
        }
    }

    private HttpResponse<String> call(String op, HttpRequest.Builder builder, String token) {
        long t0 = System.nanoTime();
        try {
            HttpResponse<String> res = http.send(builder.header("Authorization", "Bearer " + token)
                    .timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
            latencies.computeIfAbsent(op, k -> new ConcurrentLinkedQueue<>()).add(System.nanoTime() - t0);
            statuses.computeIfAbsent(res.statusCode(), k -> new AtomicLong()).incrementAndGet();
            return res;
        } catch (Exception e) {
            transportErrors.incrementAndGet();
            return null;
        }
    }

    private boolean report(double seconds) throws Exception {
        long total = latencies.values().stream().mapToLong(ConcurrentLinkedQueue::size).sum();
        System.out.printf("%n%d requests in %.2f s = %.0f req/s, %d trades%n%n", total, seconds, total / seconds, trades.get());
        System.out.printf("%-8s %8s %9s %9s %9s %9s %9s%n", "op", "count", "p50 ms", "p90 ms", "p99 ms", "p99.9 ms", "max ms");
        for (var e : new TreeMap<>(latencies).entrySet()) {
            long[] sorted = e.getValue().stream().mapToLong(Long::longValue).sorted().toArray();
            System.out.printf("%-8s %8d %9.2f %9.2f %9.2f %9.2f %9.2f%n", e.getKey(), sorted.length,
                    pct(sorted, 0.50), pct(sorted, 0.90), pct(sorted, 0.99), pct(sorted, 0.999), sorted[sorted.length - 1] / 1e6);
        }
        System.out.println("\nstatus codes: " + new TreeMap<>(statuses) + ", transport errors: " + transportErrors.get());

        JsonNode book = get("/api/orderbook/" + symbol + "?depth=1");
        boolean crossed = !book.get("bids").isEmpty() && !book.get("asks").isEmpty()
                && new BigDecimal(book.at("/bids/0/price").asText()).compareTo(new BigDecimal(book.at("/asks/0/price").asText())) >= 0;
        long serverErrors = statuses.entrySet().stream().filter(e -> e.getKey() >= 500).mapToLong(e -> e.getValue().get()).sum();
        boolean ok = serverErrors == 0 && transportErrors.get() == 0 && !crossed;
        System.out.printf("book crossed: %s, server errors: %d -> %s%n", crossed, serverErrors, ok ? "PASS" : "FAIL");
        return ok;
    }

    private static double pct(long[] sorted, double p) {
        return sorted[Math.min(sorted.length - 1, (int) Math.ceil(p * sorted.length) - 1)] / 1e6;
    }

    private String login(String user, String password) throws Exception {
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(base + "/api/auth/token"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(user, password)))
                .header("Content-Type", "application/json").build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new IllegalStateException("Login failed for " + user + ": " + res.statusCode());
        }
        return JSON.readTree(res.body()).get("accessToken").asText();
    }

    private JsonNode get(String path) throws Exception {
        return JSON.readTree(http.send(HttpRequest.newBuilder(URI.create(base + path)).build(),
                HttpResponse.BodyHandlers.ofString()).body());
    }
}
