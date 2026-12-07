package com.ome.marketdata;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class ReferencePricesTest {

    // ---------------------------------------------------------------- service

    /** A source the test controls: returns whatever is in `next` (empty = feed down). */
    static class FakeSource implements ReferencePriceSource {
        final AtomicReference<Optional<BigDecimal>> next = new AtomicReference<>(Optional.empty());

        @Override
        public String name() {
            return "fake";
        }

        @Override
        public Optional<BigDecimal> fetch(String symbol) {
            return next.get();
        }
    }

    static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-07T10:00:00Z");

        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final FakeSource source = new FakeSource();
    private final MutableClock clock = new MutableClock();
    private final ReferencePriceService service = new ReferencePriceService(source, List.of("BTC-USD"),
            Map.of("BTC-USD", new BigDecimal("90000")), Duration.ofSeconds(30), clock);

    @Test
    void usesTheConfiguredFallbackUntilTheFeedDeliversThenTheLivePrice() {
        ReferencePrice before = service.current("BTC-USD").orElseThrow();
        assertThat(before.price()).isEqualByComparingTo("90000");
        assertThat(before.source()).isEqualTo("configured");
        assertThat(before.stale()).isTrue(); // a live feed exists but hasn't answered yet

        source.next.set(Optional.of(new BigDecimal("91234.56")));
        service.refresh();

        ReferencePrice live = service.current("BTC-USD").orElseThrow();
        assertThat(live.price()).isEqualByComparingTo("91234.56");
        assertThat(live.source()).isEqualTo("fake");
        assertThat(live.stale()).isFalse();
    }

    @Test
    void keepsTheLastGoodPriceWhenTheFeedFailsAndMarksItStaleLater() {
        source.next.set(Optional.of(new BigDecimal("91000")));
        service.refresh();
        source.next.set(Optional.empty()); // feed goes down
        service.refresh();

        assertThat(service.current("BTC-USD").orElseThrow().price()).isEqualByComparingTo("91000");
        assertThat(service.current("BTC-USD").orElseThrow().stale()).isFalse();

        clock.now = clock.now.plusSeconds(31);
        assertThat(service.current("BTC-USD").orElseThrow().stale()).isTrue();
        assertThat(service.current("BTC-USD").orElseThrow().price()).isEqualByComparingTo("91000"); // still usable
    }

    @Test
    void notifiesListenersOnEveryRefreshAndSurvivesFailingListeners() {
        List<ReferencePrice> seen = new ArrayList<>();
        service.addListener(p -> {
            throw new IllegalStateException("broken listener");
        });
        service.addListener(seen::add);
        source.next.set(Optional.of(new BigDecimal("91000")));

        service.refresh();
        service.refresh();

        assertThat(seen).hasSize(2).allSatisfy(p -> assertThat(p.price()).isEqualByComparingTo("91000"));
    }

    @Test
    void withoutAFeedTheConfiguredPriceIsAuthoritativeAndUnknownSymbolsAreEmpty() {
        ReferencePriceService offline = new ReferencePriceService(null, List.of("BTC-USD"),
                Map.of("BTC-USD", new BigDecimal("50000")), Duration.ofSeconds(30), clock);
        offline.refresh();

        assertThat(offline.current("BTC-USD").orElseThrow().stale()).isFalse(); // configured on purpose
        assertThat(offline.current("DOGE-USD")).isEmpty();
    }

    // ---------------------------------------------------------------- Coinbase client (against a local fake server)

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String startServer(int status, String body, AtomicReference<String> userAgent) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/products/", exchange -> {
            if (userAgent != null) {
                userAgent.set(exchange.getRequestHeaders().getFirst("User-Agent"));
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void parsesTheCoinbaseTickerAndSendsAUserAgent() throws IOException {
        AtomicReference<String> userAgent = new AtomicReference<>();
        String url = startServer(200, """
                {"ask":"91235.00","bid":"91234.00","volume":"1234.5","trade_id":1,"price":"91234.56","size":"0.01","time":"2026-12-07T10:00:00Z"}""",
                userAgent);

        Optional<BigDecimal> price = new CoinbasePriceSource(url, Duration.ofSeconds(2)).fetch("BTC-USD");

        assertThat(price).contains(new BigDecimal("91234.56"));
        assertThat(userAgent.get()).isEqualTo("ome-exchange/0.1"); // generic: no user or project details
    }

    @Test
    void failuresReturnEmptyInsteadOfThrowing() throws IOException {
        assertThat(new CoinbasePriceSource(startServer(404, "{\"message\":\"NotFound\"}", null), Duration.ofSeconds(2))
                .fetch("NOPE-USD")).isEmpty();
        server.stop(0);
        assertThat(new CoinbasePriceSource(startServer(200, "not json", null), Duration.ofSeconds(2))
                .fetch("BTC-USD")).isEmpty();
        server.stop(0);
        assertThat(new CoinbasePriceSource(startServer(200, "{\"price\":\"0\"}", null), Duration.ofSeconds(2))
                .fetch("BTC-USD")).isEmpty();
        server.stop(0);
        server = null;
        assertThat(new CoinbasePriceSource("http://127.0.0.1:1", Duration.ofMillis(500)).fetch("BTC-USD")).isEmpty();
    }
}
