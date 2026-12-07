package com.ome.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.converter.ByteArrayMessageConverter;
import org.springframework.messaging.converter.CompositeMessageConverter;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end: real server on a random port, real STOMP clients, orders placed over REST.
 * Uses ETH-USD to stay independent of the REST tests' BTC-USD activity.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Timeout(60)
class WebSocketIntegrationTest {

    private static final String ETH = "ETH-USD";

    @LocalServerPort
    private int port;
    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SimpUserRegistry userRegistry;

    private WebSocketStompClient stompClient;
    private final List<StompSession> sessions = new ArrayList<>();

    @BeforeEach
    void setUp() {
        stompClient = new WebSocketStompClient(new StandardWebSocketClient());
        MappingJackson2MessageConverter jackson = new MappingJackson2MessageConverter();
        jackson.setObjectMapper(objectMapper);
        stompClient.setMessageConverter(new CompositeMessageConverter(List.of(new ByteArrayMessageConverter(), jackson)));
    }

    @AfterEach
    void tearDown() {
        sessions.forEach(s -> {
            if (s.isConnected()) {
                try {
                    s.disconnect();
                } catch (org.springframework.messaging.MessageDeliveryException alreadyClosed) {
                    // the server may close the session (e.g. a rejected subscription) as we disconnect
                }
            }
        });
        stompClient.stop();
    }

    // ---------------------------------------------------------------- tests

    @Test
    void publicAndPrivateFeedsDeliverTheRightMessagesToTheRightPeople() throws Exception {
        String aliceToken = token("alice", "alice123");
        String bobToken = token("bob", "bob123");

        Recorder anon = new Recorder();
        Recorder aliceRec = new Recorder();
        Recorder bobRec = new Recorder();
        StompSession anonymous = connect(null, anon);
        StompSession alice = connect(aliceToken, aliceRec);
        StompSession bob = connect(bobToken, bobRec);

        BlockingQueue<JsonNode> book = subscribe(anonymous, "/topic/orderbook." + ETH);
        BlockingQueue<JsonNode> trades = subscribe(anonymous, "/topic/trades." + ETH);
        BlockingQueue<JsonNode> aliceOrders = subscribe(alice, "/user/queue/orders");
        BlockingQueue<JsonNode> bobOrders = subscribe(bob, "/user/queue/orders");
        awaitUserSubscription("alice");
        awaitUserSubscription("bob");
        Thread.sleep(200); // topic subscriptions are registered asynchronously by the broker

        long askId = placeLimit(aliceToken, "SELL", "3000", "2");
        long bidId = placeLimit(bobToken, "BUY", "3000.50", "0.5");

        // --- public book deltas: alice's ask appears, then shrinks after bob's trade
        JsonNode delta1 = poll(book);
        JsonNode delta2 = poll(book);
        assertThat(delta1.at("/asks/0/price").asText()).isEqualTo("3000");
        assertThat(delta1.at("/asks/0/quantity").asText()).isEqualTo("2");
        assertThat(delta2.at("/asks/0/quantity").asText()).isEqualTo("1.5");
        assertThat(delta2.get("bids")).isEmpty(); // bob was fully filled, nothing rested
        assertThat(delta2.get("sequence").asLong()).isGreaterThan(delta1.get("sequence").asLong());

        // --- public trades
        JsonNode trade = poll(trades);
        assertThat(trade.get("symbol").asText()).isEqualTo(ETH);
        assertThat(trade.get("price").asText()).isEqualTo("3000");
        assertThat(trade.get("quantity").asText()).isEqualTo("0.5");
        assertThat(trade.get("takerSide").asText()).isEqualTo("BUY");

        // --- private updates: alice sees NEW then PARTIALLY_FILLED for her order only
        JsonNode a1 = poll(aliceOrders);
        JsonNode a2 = poll(aliceOrders);
        assertThat(a1.get("orderId").asLong()).isEqualTo(askId);
        assertThat(a1.get("status").asText()).isEqualTo("NEW");
        assertThat(a2.get("orderId").asLong()).isEqualTo(askId);
        assertThat(a2.get("status").asText()).isEqualTo("PARTIALLY_FILLED");
        assertThat(a2.get("filledQuantity").asText()).isEqualTo("0.5");

        // bob gets exactly one update (accepted + filled in a single command), only for his order
        JsonNode b1 = poll(bobOrders);
        assertThat(b1.get("orderId").asLong()).isEqualTo(bidId);
        assertThat(b1.get("status").asText()).isEqualTo("FILLED");
        assertThat(bobOrders.poll(300, TimeUnit.MILLISECONDS)).isNull();
        assertThat(aliceOrders.poll(300, TimeUnit.MILLISECONDS)).isNull();

        assertThat(anon.errors).isEmpty();
        assertThat(aliceRec.errors).isEmpty();
        assertThat(bobRec.errors).isEmpty();

        // cleanup: cancel alice's remaining ask so other tests start from a clean ETH book
        rest.exchange("/api/orders/" + askId, HttpMethod.DELETE,
                new HttpEntity<>(authHeaders(aliceToken)), String.class);
    }

    @Test
    void anonymousSessionCannotSubscribeToPrivateQueue() throws Exception {
        Recorder rec = new Recorder();
        StompSession anonymous = connect(null, rec);

        anonymous.subscribe("/user/queue/orders", rec);

        waitUntil(() -> !rec.errors.isEmpty(), "server refused the subscription");
        assertThat(rec.errors.peek()).contains("ERROR");
    }

    @Test
    void connectWithInvalidTokenIsRefused() throws Exception {
        Recorder rec = new Recorder();
        StompHeaders headers = new StompHeaders();
        headers.add("Authorization", "Bearer forged.token.value");

        boolean connected;
        try {
            StompSession s = stompClient.connectAsync(url(), new WebSocketHttpHeaders(), headers, rec).get(5, TimeUnit.SECONDS);
            sessions.add(s);
            connected = true;
        } catch (ExecutionException e) {
            connected = false;
        }

        if (connected) {
            // Some clients complete the future before reading the ERROR frame; then it must arrive.
            waitUntil(() -> !rec.errors.isEmpty(), "server refused the connection");
        }
        assertThat(connected && rec.errors.isEmpty()).isFalse();
    }

    // ---------------------------------------------------------------- helpers

    private String url() {
        return "ws://localhost:" + port + "/ws";
    }

    private StompSession connect(String token, Recorder handler) throws Exception {
        StompHeaders headers = new StompHeaders();
        if (token != null) {
            headers.add("Authorization", "Bearer " + token);
        }
        StompSession session = stompClient.connectAsync(url(), new WebSocketHttpHeaders(), headers, handler)
                .get(5, TimeUnit.SECONDS);
        sessions.add(session);
        return session;
    }

    private BlockingQueue<JsonNode> subscribe(StompSession session, String destination) {
        BlockingQueue<JsonNode> queue = new LinkedBlockingQueue<>();
        session.subscribe(destination, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return byte[].class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                try {
                    queue.add(objectMapper.readTree((byte[]) payload));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        });
        return queue;
    }

    private void awaitUserSubscription(String user) throws InterruptedException {
        waitUntil(() -> userRegistry.getUser(user) != null && userRegistry.getUser(user).getSessions().stream()
                        .anyMatch(s -> s.getSubscriptions().stream().anyMatch(sub -> sub.getDestination().equals("/user/queue/orders"))),
                user + " subscribed");
    }

    private static JsonNode poll(BlockingQueue<JsonNode> queue) throws InterruptedException {
        JsonNode node = queue.poll(5, TimeUnit.SECONDS);
        assertThat(node).as("expected a message within 5s").isNotNull();
        return node;
    }

    private String token(String user, String password) {
        ResponseEntity<Map> res = rest.postForEntity("/api/auth/token",
                Map.of("username", user, "password", password), Map.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        return (String) res.getBody().get("accessToken");
    }

    private HttpHeaders authHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private long placeLimit(String token, String side, String price, String qty) throws Exception {
        Map<String, String> body = Map.of("symbol", ETH, "side", side, "type", "LIMIT", "price", price, "quantity", qty);
        ResponseEntity<String> res = rest.postForEntity("/api/orders", new HttpEntity<>(body, authHeaders(token)), String.class);
        assertThat(res.getStatusCode()).as(res.getBody()).isEqualTo(HttpStatus.CREATED);
        return objectMapper.readTree(res.getBody()).at("/order/orderId").asLong();
    }

    private static void waitUntil(BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for: " + what);
            }
            Thread.sleep(20);
        }
    }

    /** Records ERROR frames and transport/handler failures for a session. */
    static class Recorder extends StompSessionHandlerAdapter {
        final BlockingQueue<String> errors = new LinkedBlockingQueue<>();

        @Override
        public Type getPayloadType(StompHeaders headers) {
            return byte[].class;
        }

        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            errors.add("ERROR " + headers.getFirst("message"));
        }

        @Override
        public void handleException(StompSession session, StompCommand command, StompHeaders headers,
                                    byte[] payload, Throwable exception) {
            errors.add("EXCEPTION " + exception.getMessage());
        }

        @Override
        public void handleTransportError(StompSession session, Throwable exception) {
            errors.add("TRANSPORT " + exception.getMessage());
        }
    }
}
