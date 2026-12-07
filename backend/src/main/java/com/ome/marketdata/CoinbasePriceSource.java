package com.ome.marketdata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

/**
 * Live prices from Coinbase Exchange's public market data API
 * ({@code GET /products/{product}/ticker}). No API key or account: these are anonymous public
 * requests and nothing about our users is sent. Product ids match our symbols (BTC-USD, ETH-USD).
 */
public class CoinbasePriceSource implements ReferencePriceSource {

    private static final Logger log = LoggerFactory.getLogger(CoinbasePriceSource.class);

    private final String baseUrl;
    private final Duration timeout;
    private final HttpClient http;
    private final ObjectMapper json = new ObjectMapper();

    public CoinbasePriceSource(String baseUrl, Duration timeout) {
        this.baseUrl = baseUrl.replaceAll("/$", "");
        this.timeout = timeout;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    @Override
    public String name() {
        return "coinbase";
    }

    @Override
    public Optional<BigDecimal> fetch(String symbol) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/products/" + symbol + "/ticker"))
                    .timeout(timeout)
                    .header("Accept", "application/json")
                    .header("User-Agent", "ome-exchange/0.1") // Coinbase rejects requests without one
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.debug("Coinbase ticker for {} returned HTTP {}", symbol, response.statusCode());
                return Optional.empty();
            }
            JsonNode price = json.readTree(response.body()).get("price");
            if (price == null || !price.isTextual()) {
                return Optional.empty();
            }
            BigDecimal value = new BigDecimal(price.asText());
            return value.signum() > 0 ? Optional.of(value) : Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            log.debug("Coinbase ticker for {} failed: {}", symbol, e.toString());
            return Optional.empty();
        }
    }
}
