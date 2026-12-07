package com.ome.marketmaker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The whole app with the market maker running against the configured reference price
 * (BTC 50,000 in tests; no internet). Users see a full book at real prices and can trade.
 */
@SpringBootTest(properties = {
        "ome.market-maker.enabled=true",
        "ome.market-maker.refresh-interval=100ms",
        "ome.reference-prices.refresh-interval=100ms"
})
@AutoConfigureMockMvc
@Timeout(60)
class MarketMakerIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;

    @Test
    void keepsAFullBookAroundTheReferencePriceAndTradesWithUsers() throws Exception {
        mvc.perform(get("/api/reference/BTC-USD"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.price").value("50000"))
                .andExpect(jsonPath("$.source").value("configured"));

        // 5 levels per side: best quotes 2 bp from 50,000 (49,990 / 50,010), then 3 bp apart.
        JsonNode book = awaitBook(b -> b.get("bids").size() == 5 && b.get("asks").size() == 5);
        assertThat(book.at("/bids/0/price").asText()).isEqualTo("49990");
        assertThat(book.at("/asks/0/price").asText()).isEqualTo("50010");
        assertThat(book.at("/asks/0/quantity").asText()).isEqualTo("0.05");
        assertThat(book.at("/asks/4/price").asText()).isEqualTo("50070");

        // A user lifts the best offer: it trades at the market maker's real price...
        String token = token();
        JsonNode placed = json.readTree(mvc.perform(post("/api/orders").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"symbol\":\"BTC-USD\",\"side\":\"BUY\",\"type\":\"LIMIT\",\"price\":\"50010\",\"quantity\":\"0.05\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        assertThat(placed.at("/order/status").asText()).isEqualTo("FILLED");
        assertThat(placed.at("/trades/0/price").asText()).isEqualTo("50010");

        // ...and the market maker replenishes the level on its next cycle.
        awaitBook(b -> b.get("asks").size() == 5 && b.at("/asks/0/price").asText().equals("50010")
                && new BigDecimal(b.at("/asks/0/quantity").asText()).compareTo(new BigDecimal("0.05")) == 0);
    }

    @Test
    void ethIsQuotedToo() throws Exception {
        JsonNode book = awaitBook("ETH-USD", b -> b.get("bids").size() == 5 && b.get("asks").size() == 5);
        assertThat(new BigDecimal(book.at("/bids/0/price").asText())).isLessThan(new BigDecimal("3000"));
        assertThat(new BigDecimal(book.at("/asks/0/price").asText())).isGreaterThan(new BigDecimal("3000"));
    }

    private JsonNode awaitBook(Predicate<JsonNode> condition) throws Exception {
        return awaitBook("BTC-USD", condition);
    }

    private JsonNode awaitBook(String symbol, Predicate<JsonNode> condition) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        JsonNode book;
        do {
            book = json.readTree(mvc.perform(get("/api/orderbook/" + symbol)).andReturn().getResponse().getContentAsString());
            if (condition.test(book)) {
                return book;
            }
            Thread.sleep(50);
        } while (System.currentTimeMillis() < deadline);
        throw new AssertionError("Book never reached the expected state: " + book);
    }

    private String token() throws Exception {
        return json.readTree(mvc.perform(post("/api/auth/token").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"alice123\"}"))
                .andReturn().getResponse().getContentAsString()).get("accessToken").asText();
    }
}
