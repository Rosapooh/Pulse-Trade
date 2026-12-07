package com.ome.account;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Balances through the real API with realistic starting funds ($100,000, 1 BTC, 10 ETH) and the
 * test reference prices (BTC 50,000, ETH 3,000), so the starting portfolio is worth $180,000.
 */
@SpringBootTest(properties = {
        "ome.accounts.starting-balances[USD]=100000",
        "ome.accounts.starting-balances[BTC]=1",
        "ome.accounts.starting-balances[ETH]=10"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD) // fresh balances per test
class AccountIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;

    @Test
    void newAccountsStartWithTheConfiguredPortfolioValuedAtReferencePrices() throws Exception {
        String alice = token("alice", "alice123");

        mvc.perform(get("/api/account").header("Authorization", "Bearer " + alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.account").value("alice"))
                .andExpect(jsonPath("$.totalValueUsd").value("180000"))
                .andExpect(jsonPath("$.startingValueUsd").value("180000"))
                .andExpect(jsonPath("$.pnlUsd").value("0"))
                .andExpect(jsonPath("$.balances[?(@.asset=='USD')].available").value("100000"))
                .andExpect(jsonPath("$.balances[?(@.asset=='BTC')].valueUsd").value("50000"));
        mvc.perform(get("/api/account")).andExpect(status().isUnauthorized());
    }

    @Test
    void ordersBeyondAvailableFundsAreRefusedWithTheAmounts() throws Exception {
        String alice = token("alice", "alice123");

        place(alice, "BUY", "LIMIT", "50000", "3")                  // needs 150,000 USD
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errors[0].code").value("INSUFFICIENT_BALANCE"))
                .andExpect(jsonPath("$.errors[0].message").value("Insufficient USD: available 100000, required 150000"));
        place(alice, "SELL", "LIMIT", "50000", "1.5")                // has only 1 BTC
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errors[0].message").value("Insufficient BTC: available 1, required 1.5"));
        place(alice, "BUY", "MARKET", null, "2")                     // valued at 50,000 + 10% band = 110,000
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errors[0].message").value("Insufficient USD: available 100000, required 110000"));
    }

    @Test
    void openOrdersHoldFundsUntilCancelled() throws Exception {
        String alice = token("alice", "alice123");
        long id = body(place(alice, "BUY", "LIMIT", "49000", "1").andExpect(status().isCreated())).at("/order/orderId").asLong();

        JsonNode usd = balance(alice, "USD");
        assertThat(usd.get("held").asText()).isEqualTo("49000");
        assertThat(usd.get("available").asText()).isEqualTo("51000");
        place(alice, "BUY", "LIMIT", "49000", "1.1").andExpect(status().isUnprocessableEntity()); // held funds count

        mvc.perform(delete("/api/orders/" + id).header("Authorization", "Bearer " + alice)).andExpect(status().isOk());
        assertThat(balance(alice, "USD").get("available").asText()).isEqualTo("100000");
    }

    @Test
    void tradesSettleBalancesAndShowUpAsTradingPnl() throws Exception {
        String alice = token("alice", "alice123");
        String bob = token("bob", "bob123");

        place(alice, "SELL", "LIMIT", "50500", "0.5").andExpect(status().isCreated()); // 1% above reference
        place(bob, "BUY", "LIMIT", "50500", "0.5").andExpect(status().isCreated());

        assertThat(balance(alice, "USD").get("total").asText()).isEqualTo("125250");
        assertThat(balance(alice, "BTC").get("total").asText()).isEqualTo("0.5");
        assertThat(balance(bob, "BTC").get("total").asText()).isEqualTo("1.5");
        assertThat(balance(bob, "USD").get("total").asText()).isEqualTo("74750");
        // Alice sold 0.5 BTC for 250 more than its reference value; Bob paid 250 more.
        assertThat(account(alice).get("pnlUsd").asText()).isEqualTo("250");
        assertThat(account(bob).get("pnlUsd").asText()).isEqualTo("-250");
    }

    @Test
    void depositsAddFundsWithoutCountingAsTradingProfit() throws Exception {
        String alice = token("alice", "alice123");

        deposit(alice, "USD", "25000.50").andExpect(status().isOk())
                .andExpect(jsonPath("$.balances[?(@.asset=='USD')].available").value("125000.5"))
                .andExpect(jsonPath("$.totalValueUsd").value("205000.5"))
                .andExpect(jsonPath("$.startingValueUsd").value("205000.5"))
                .andExpect(jsonPath("$.pnlUsd").value("0"));
        deposit(alice, "eth", "2.5").andExpect(status().isOk())           // asset is case-insensitive
                .andExpect(jsonPath("$.balances[?(@.asset=='ETH')].total").value("12.5"))
                .andExpect(jsonPath("$.pnlUsd").value("0"));

        // the new funds can be traded right away: 2.5 BTC at 50,000 needs 125,000 USD
        place(alice, "BUY", "LIMIT", "50000", "2.5").andExpect(status().isCreated());
        mvc.perform(get("/api/account/deposit-assets").header("Authorization", "Bearer " + alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0]").value("USD"))
                .andExpect(jsonPath("$.length()").value(3));                // USD, BTC, ETH
    }

    @Test
    void invalidDepositsAreRefusedWithAReason() throws Exception {
        String alice = token("alice", "alice123");

        deposit(alice, "DOGE", "100").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Deposit rejected"))
                .andExpect(jsonPath("$.errors[0].code").value("UNKNOWN_ASSET"));
        deposit(alice, "USD", "-5").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].code").value("INVALID_QUANTITY"));
        deposit(alice, "USD", "10.001").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].message").value("USD amounts must be a multiple of 0.01"));
        deposit(alice, "BTC", "0.00001").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].code").value("INVALID_LOT_SIZE"));
        deposit(alice, "BTC", "20.0001").andExpect(status().isBadRequest())   // ≈ 1,000,005 USD
                .andExpect(jsonPath("$.errors[0].code").value("MAX_DEPOSIT_EXCEEDED"))
                .andExpect(jsonPath("$.errors[0].message").value("A single deposit can be worth at most 1000000 USD"));
        mvc.perform(post("/api/account/deposits").header("Authorization", "Bearer " + alice)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"asset\":\"USD\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/account/deposits").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"asset\":\"USD\",\"amount\":\"1\"}"))
                .andExpect(status().isUnauthorized());

        assertThat(balance(alice, "USD").get("total").asText()).isEqualTo("100000"); // nothing was credited
    }

    // ---------------------------------------------------------------- helpers

    private ResultActions deposit(String token, String asset, String amount) throws Exception {
        return mvc.perform(post("/api/account/deposits").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"asset\":\"%s\",\"amount\":\"%s\"}".formatted(asset, amount)));
    }

    private ResultActions place(String token, String side, String type, String price, String qty) throws Exception {
        String priceField = price == null ? "" : "\"price\":\"" + price + "\",";
        return mvc.perform(post("/api/orders").header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"symbol\":\"BTC-USD\",\"side\":\"%s\",\"type\":\"%s\",%s\"quantity\":\"%s\"}"
                        .formatted(side, type, priceField, qty)));
    }

    private JsonNode account(String token) throws Exception {
        return body(mvc.perform(get("/api/account").header("Authorization", "Bearer " + token)));
    }

    private JsonNode balance(String token, String asset) throws Exception {
        for (JsonNode b : account(token).get("balances")) {
            if (b.get("asset").asText().equals(asset)) {
                return b;
            }
        }
        throw new AssertionError("no " + asset + " balance");
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private String token(String user, String password) throws Exception {
        return body(mvc.perform(post("/api/auth/token").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(user, password)))).get("accessToken").asText();
    }

}
