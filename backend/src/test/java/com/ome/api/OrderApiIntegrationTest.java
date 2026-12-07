package com.ome.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Full-stack REST tests: HTTP → security → validation → risk → sequencer → engine → stores.
 * The engine keeps state across tests, so every test cancels its open orders afterwards and
 * keeps prices near 50,000 (inside the ±10% band around any previous trade).
 */
@SpringBootTest
@AutoConfigureMockMvc
class OrderApiIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;

    private String alice;
    private String bob;

    @BeforeEach
    void login() throws Exception {
        alice = token("alice", "alice123");
        bob = token("bob", "bob123");
    }

    @AfterEach
    void cancelOpenOrders() throws Exception {
        for (String user : new String[]{alice, bob}) {
            JsonNode open = body(mvc.perform(get("/api/orders").param("limit", "500").header("Authorization", bearer(user))));
            for (JsonNode o : open) {
                mvc.perform(delete("/api/orders/" + o.get("orderId").asLong()).header("Authorization", bearer(user)));
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private String token(String user, String password) throws Exception {
        String res = mvc.perform(post("/api/auth/token").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(user, password)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(res).get("accessToken").asText();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private ResultActions place(String token, String body) throws Exception {
        return mvc.perform(post("/api/orders").header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions limit(String token, String side, String price, String qty) throws Exception {
        return place(token, """
                {"symbol":"BTC-USD","side":"%s","type":"LIMIT","price":"%s","quantity":"%s"}
                """.formatted(side, price, qty));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private long orderId(ResultActions result) throws Exception {
        return body(result).at("/order/orderId").asLong();
    }

    // ---------------------------------------------------------------- auth

    @Nested
    class Authentication {

        @Test
        void loginReturnsBearerToken() throws Exception {
            mvc.perform(post("/api/auth/token").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"alice\",\"password\":\"alice123\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.tokenType").value("Bearer"))
                    .andExpect(jsonPath("$.expiresIn").isNumber())
                    .andExpect(jsonPath("$.accessToken").isString());
        }

        @Test
        void badCredentialsAre401() throws Exception {
            for (String creds : new String[]{
                    "{\"username\":\"alice\",\"password\":\"wrong\"}",
                    "{\"username\":\"mallory\",\"password\":\"x\"}"}) {
                mvc.perform(post("/api/auth/token").contentType(MediaType.APPLICATION_JSON).content(creds))
                        .andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.detail").value("Invalid username or password"));
            }
        }

        @Test
        void missingCredentialFieldsAre400() throws Exception {
            mvc.perform(post("/api/auth/token").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"alice\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0].field").value("password"));
        }

        @Test
        void ordersRequireAValidToken() throws Exception {
            mvc.perform(get("/api/orders")).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/orders").header("Authorization", "Bearer not-a-jwt")).andExpect(status().isUnauthorized());
            mvc.perform(post("/api/orders").contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    // ---------------------------------------------------------------- market data

    @Nested
    class PublicMarketData {

        @Test
        void instrumentsArePublicAndDecimalsAreStrings() throws Exception {
            mvc.perform(get("/api/instruments"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].symbol").value("BTC-USD"))
                    .andExpect(jsonPath("$[0].tickSize").value("0.01"))
                    .andExpect(jsonPath("$[0].lotSize").value("0.0001"))
                    .andExpect(jsonPath("$[0].status").value("ACTIVE"))
                    .andExpect(jsonPath("$[0].maxOrderQuantity").value("100"));
        }

        @Test
        void orderBookReflectsRestingOrdersAndSequenceAdvances() throws Exception {
            long seqBefore = body(mvc.perform(get("/api/orderbook/BTC-USD"))).get("sequence").asLong();
            limit(alice, "BUY", "49000.50", "0.25").andExpect(status().isCreated());

            mvc.perform(get("/api/orderbook/BTC-USD").param("depth", "5"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.symbol").value("BTC-USD"))
                    .andExpect(jsonPath("$.bids[0].price").value("49000.5"))
                    .andExpect(jsonPath("$.bids[0].quantity").value("0.25"))
                    .andExpect(jsonPath("$.bids[0].orderCount").value(1));
            assertThat(body(mvc.perform(get("/api/orderbook/BTC-USD"))).get("sequence").asLong()).isGreaterThan(seqBefore);
        }

        @Test
        void unknownSymbolIs404() throws Exception {
            mvc.perform(get("/api/orderbook/DOGE-USD")).andExpect(status().isNotFound());
            mvc.perform(get("/api/trades/DOGE-USD")).andExpect(status().isNotFound());
            mvc.perform(get("/api/instruments/DOGE-USD")).andExpect(status().isNotFound());
        }

        @Test
        void invalidQueryParametersAre400() throws Exception {
            mvc.perform(get("/api/orderbook/BTC-USD").param("depth", "0"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0].field").value("depth"));
            mvc.perform(get("/api/orderbook/BTC-USD").param("depth", "abc")).andExpect(status().isBadRequest());
            mvc.perform(get("/api/trades/BTC-USD").param("limit", "5000")).andExpect(status().isBadRequest());
        }

        @Test
        void unknownPathIs404Not500() throws Exception {
            mvc.perform(get("/api/does-not-exist").header("Authorization", bearer(alice)))
                    .andExpect(status().isNotFound());
        }
    }

    // ---------------------------------------------------------------- trading

    @Nested
    class Trading {

        @Test
        void restingLimitOrderIsCreated() throws Exception {
            ResultActions result = limit(alice, "BUY", "49500", "0.5");
            long id = orderId(result);

            result.andExpect(status().isCreated())
                    .andExpect(header().string("Location", endsWith("/api/orders/" + id)))
                    .andExpect(jsonPath("$.order.status").value("NEW"))
                    .andExpect(jsonPath("$.order.symbol").value("BTC-USD"))
                    .andExpect(jsonPath("$.order.side").value("BUY"))
                    .andExpect(jsonPath("$.order.timeInForce").value("GTC"))
                    .andExpect(jsonPath("$.order.price").value("49500"))
                    .andExpect(jsonPath("$.order.quantity").value("0.5"))
                    .andExpect(jsonPath("$.order.filledQuantity").value("0"))
                    .andExpect(jsonPath("$.order.remainingQuantity").value("0.5"))
                    .andExpect(jsonPath("$.order.averagePrice").doesNotExist())
                    .andExpect(jsonPath("$.trades").isEmpty());
        }

        @Test
        void crossingOrdersTradeAtMakerPrice() throws Exception {
            long makerId = orderId(limit(alice, "SELL", "50000", "1").andExpect(status().isCreated()));

            JsonNode taker = body(limit(bob, "buy", "50100", "0.4").andExpect(status().isCreated()));

            assertThat(taker.at("/order/status").asText()).isEqualTo("FILLED");
            assertThat(taker.at("/order/averagePrice").asText()).isEqualTo("50000");
            assertThat(taker.at("/trades/0/price").asText()).isEqualTo("50000");
            assertThat(taker.at("/trades/0/quantity").asText()).isEqualTo("0.4");
            assertThat(taker.at("/trades/0/takerSide").asText()).isEqualTo("BUY");
            long tradeId = taker.at("/trades/0/tradeId").asLong();

            mvc.perform(get("/api/orders/" + makerId).header("Authorization", bearer(alice)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("PARTIALLY_FILLED"))
                    .andExpect(jsonPath("$.filledQuantity").value("0.4"))
                    .andExpect(jsonPath("$.remainingQuantity").value("0.6"));

            mvc.perform(get("/api/trades/BTC-USD").param("limit", "5"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].tradeId").value(tradeId));
        }

        @Test
        void marketOrderOnEmptySideIsCancelledNotRejected() throws Exception {
            place(alice, "{\"symbol\":\"BTC-USD\",\"side\":\"SELL\",\"type\":\"MARKET\",\"quantity\":\"0.1\"}")
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.order.status").value("CANCELLED"))
                    .andExpect(jsonPath("$.order.cancelReason").value("UNFILLED_REMAINDER"))
                    .andExpect(jsonPath("$.order.price").doesNotExist())
                    .andExpect(jsonPath("$.order.timeInForce").value("IOC"));
        }

        @Test
        void accountComesFromTokenNotFromBody() throws Exception {
            long id = orderId(place(alice, """
                    {"symbol":"BTC-USD","side":"BUY","type":"LIMIT","price":"49000","quantity":"0.1","accountId":"bob"}
                    """).andExpect(status().isCreated()));

            mvc.perform(get("/api/orders/" + id).header("Authorization", bearer(alice))).andExpect(status().isOk());
            mvc.perform(get("/api/orders/" + id).header("Authorization", bearer(bob))).andExpect(status().isNotFound());
        }
    }

    // ---------------------------------------------------------------- rejections

    @Nested
    class Rejections {

        @Test
        void invalidOrderIs400WithAllErrors() throws Exception {
            limit(alice, "BUY", "50000.001", "0.00001")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.stage").value("VALIDATION"))
                    .andExpect(jsonPath("$.errors.length()").value(2))
                    .andExpect(jsonPath("$.errors[?(@.code=='INVALID_TICK_SIZE')]").exists())
                    .andExpect(jsonPath("$.errors[?(@.code=='INVALID_LOT_SIZE')]").exists());
        }

        @Test
        void missingRequiredFieldsAre400() throws Exception {
            place(alice, "{\"symbol\":\"BTC-USD\"}")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[?(@.field=='side')]").exists())
                    .andExpect(jsonPath("$.errors[?(@.field=='quantity')]").exists());
        }

        @Test
        void unknownEnumValueIs400() throws Exception {
            place(alice, "{\"symbol\":\"BTC-USD\",\"side\":\"HOLD\",\"type\":\"LIMIT\",\"price\":\"1\",\"quantity\":\"1\"}")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0].code").value("INVALID_FORMAT"));
        }

        @Test
        void riskBreachIs422() throws Exception {
            limit(alice, "BUY", "40000", "101")
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.stage").value("RISK"))
                    .andExpect(jsonPath("$.errors[?(@.code=='MAX_QUANTITY_EXCEEDED')]").exists());
        }

        @Test
        void unknownSymbolIs400ValidationError() throws Exception {
            place(alice, "{\"symbol\":\"DOGE-USD\",\"side\":\"BUY\",\"type\":\"LIMIT\",\"price\":\"1\",\"quantity\":\"1\"}")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0].code").value("UNKNOWN_SYMBOL"));
        }
    }

    // ---------------------------------------------------------------- order management

    @Nested
    class OrderManagement {

        @Test
        void cancelOpenOrderThenCancelAgainIs409() throws Exception {
            long id = orderId(limit(alice, "BUY", "49000", "0.3"));

            mvc.perform(delete("/api/orders/" + id).header("Authorization", bearer(alice)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("CANCELLED"))
                    .andExpect(jsonPath("$.cancelReason").value("USER_REQUESTED"))
                    .andExpect(jsonPath("$.remainingQuantity").value("0"));

            mvc.perform(delete("/api/orders/" + id).header("Authorization", bearer(alice)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.orderStatus").value("CANCELLED"));
        }

        @Test
        void usersCannotSeeOrCancelEachOthersOrders() throws Exception {
            long id = orderId(limit(alice, "BUY", "49000", "0.3"));

            mvc.perform(get("/api/orders/" + id).header("Authorization", bearer(bob))).andExpect(status().isNotFound());
            mvc.perform(delete("/api/orders/" + id).header("Authorization", bearer(bob))).andExpect(status().isNotFound());
            mvc.perform(get("/api/orders/" + id).header("Authorization", bearer(alice)))
                    .andExpect(jsonPath("$.status").value("NEW")); // untouched
        }

        @Test
        void unknownOrderIs404() throws Exception {
            mvc.perform(get("/api/orders/999999999").header("Authorization", bearer(alice))).andExpect(status().isNotFound());
        }

        @Test
        void listFiltersByStatusAndSymbolNewestFirst() throws Exception {
            long first = orderId(limit(alice, "BUY", "49000", "0.1"));
            long second = orderId(limit(alice, "BUY", "49001", "0.1"));
            mvc.perform(delete("/api/orders/" + first).header("Authorization", bearer(alice)));

            JsonNode open = body(mvc.perform(get("/api/orders").header("Authorization", bearer(alice))));
            assertThat(open).extracting(n -> n.get("orderId").asLong()).contains(second).doesNotContain(first);

            JsonNode all = body(mvc.perform(get("/api/orders").param("status", "ALL").header("Authorization", bearer(alice))));
            assertThat(all.get(0).get("orderId").asLong()).isEqualTo(second);
            assertThat(all).extracting(n -> n.get("orderId").asLong()).contains(first, second);

            JsonNode eth = body(mvc.perform(get("/api/orders").param("status", "ALL").param("symbol", "ETH-USD")
                    .header("Authorization", bearer(alice))));
            assertThat(eth).isEmpty();
        }
    }
}
