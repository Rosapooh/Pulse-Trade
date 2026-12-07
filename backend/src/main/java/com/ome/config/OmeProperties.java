package com.ome.config;

import com.ome.domain.Instrument;
import com.ome.domain.RiskLimits;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Typed configuration bound from the {@code ome.*} section of application.yml.
 * Startup fails fast if the configuration is invalid.
 */
@Validated
@ConfigurationProperties(prefix = "ome")
public record OmeProperties(
        @NotEmpty @Valid List<InstrumentConfig> instruments,
        @Valid Engine engine,
        @Valid MarketData marketData,
        @Valid Persistence persistence,
        @Valid ReferencePrices referencePrices,
        @Valid MarketMaker marketMaker,
        @Valid Accounts accounts,
        @NotNull @Valid Security security,
        @Valid Cors cors
) {

    public OmeProperties {
        engine = engine == null ? new Engine(null, null, null) : engine;
        marketData = marketData == null ? new MarketData(null) : marketData;
        persistence = persistence == null ? new Persistence(null, null, null, null) : persistence;
        referencePrices = referencePrices == null ? new ReferencePrices(null, null, null, null, null) : referencePrices;
        marketMaker = marketMaker == null ? new MarketMaker(null, null, null, null, null, null) : marketMaker;
        accounts = accounts == null ? new Accounts(null, null, null, null) : accounts;
        cors = cors == null ? new Cors(List.of()) : cors;
    }

    /** Sequencer settings. */
    public record Engine(
            @Positive Integer queueCapacity,
            Duration shutdownTimeout,
            Duration requestTimeout
    ) {
        public Engine {
            queueCapacity = queueCapacity == null ? 10_000 : queueCapacity;
            shutdownTimeout = shutdownTimeout == null ? Duration.ofSeconds(10) : shutdownTimeout;
            requestTimeout = requestTimeout == null ? Duration.ofSeconds(5) : requestTimeout;
        }
    }

    /**
     * @param snapshotInterval        take an engine snapshot every N commands per symbol
     * @param snapshotsToKeep         snapshots retained per symbol
     * @param projectionQueueCapacity pending history writes before the engine blocks
     * @param projectionBatchSize     changes written per database transaction
     */
    public record Persistence(
            @Positive Long snapshotInterval,
            @Positive Integer snapshotsToKeep,
            @Positive Integer projectionQueueCapacity,
            @Positive Integer projectionBatchSize
    ) {
        public Persistence {
            snapshotInterval = snapshotInterval == null ? 10_000L : snapshotInterval;
            snapshotsToKeep = snapshotsToKeep == null ? 3 : snapshotsToKeep;
            projectionQueueCapacity = projectionQueueCapacity == null ? 100_000 : projectionQueueCapacity;
            projectionBatchSize = projectionBatchSize == null ? 500 : projectionBatchSize;
        }
    }

    /**
     * Live real-world prices (the band anchor and market-maker reference).
     *
     * @param provider    coinbase | none (none = use each instrument's configured reference-price)
     * @param staleAfter  a live price older than this is reported as stale
     */
    public record ReferencePrices(String provider, String url, Duration refreshInterval, Duration timeout,
                                  Duration staleAfter) {
        public ReferencePrices {
            provider = provider == null ? "coinbase" : provider;
            url = url == null ? "https://api.exchange.coinbase.com" : url;
            refreshInterval = refreshInterval == null ? Duration.ofSeconds(2) : refreshInterval;
            timeout = timeout == null ? Duration.ofSeconds(3) : timeout;
            staleAfter = staleAfter == null ? Duration.ofSeconds(30) : staleAfter;
        }
    }

    /**
     * Built-in liquidity provider.
     *
     * @param account   trading account it uses (not a login user)
     * @param spreadBps distance of the best quotes from the reference price, in basis points (1 bp = 0.01%)
     * @param stepBps   distance between quote levels, in basis points
     */
    public record MarketMaker(Boolean enabled, String account, @Positive Integer levels, @Positive BigDecimal spreadBps,
                              @Positive BigDecimal stepBps, Duration refreshInterval) {
        public MarketMaker {
            enabled = enabled == null || enabled;
            account = account == null ? "market-maker" : account;
            levels = levels == null ? 5 : levels;
            spreadBps = spreadBps == null ? new BigDecimal("2") : spreadBps;
            stepBps = stepBps == null ? new BigDecimal("3") : stepBps;
            refreshInterval = refreshInterval == null ? Duration.ofSeconds(2) : refreshInterval;
        }
    }

    /**
     * Trader balances.
     *
     * @param startingBalances what every new account starts with, per asset; empty by default, so
     *                         traders fund their account with deposits
     * @param unlimited        accounts that are not balance-checked (the market maker is always added)
     * @param maxDepositUsd    largest single deposit, valued in USD at the live reference price
     */
    public record Accounts(Boolean enabled, Map<String, BigDecimal> startingBalances, List<String> unlimited,
                           @Positive BigDecimal maxDepositUsd) {
        public Accounts {
            enabled = enabled == null || enabled;
            startingBalances = startingBalances == null ? Map.of() : startingBalances;
            unlimited = unlimited == null ? List.of() : unlimited;
            maxDepositUsd = maxDepositUsd == null ? new BigDecimal("1000000") : maxDepositUsd;
        }
    }

    public record MarketData(@Positive Integer recentTrades) {
        public MarketData {
            recentTrades = recentTrades == null ? 1_000 : recentTrades;
        }
    }

    public record Security(@NotNull @Valid Jwt jwt, @Valid List<UserConfig> users) {
        public Security {
            users = users == null ? List.of() : users;
        }
    }

    /**
     * @param secret HS256 signing key; at least 32 bytes (256 bits)
     * @param ttl    token lifetime
     */
    public record Jwt(
            @NotBlank @Size(min = 32, message = "must be at least 32 characters") String secret,
            Duration ttl
    ) {
        public Jwt {
            ttl = ttl == null ? Duration.ofHours(1) : ttl;
        }
    }

    /** @param password with an encoder prefix, e.g. {bcrypt}$2a$... or {noop}secret (dev only) */
    public record UserConfig(@NotBlank String username, @NotBlank String password) {
        @Override
        public String toString() {
            return "UserConfig[username=" + username + ", password=***]";
        }
    }

    /**
     * Static instrument definition used to seed the engine on startup.
     * Risk limits are optional; an omitted limit is not enforced.
     */
    public record InstrumentConfig(
            @NotBlank String symbol,
            @NotNull @Positive BigDecimal tickSize,
            @NotNull @Positive BigDecimal lotSize,
            @Positive BigDecimal maxOrderQuantity,
            @Positive BigDecimal maxOrderNotional,
            @Positive BigDecimal priceBandPercent,
            @Positive BigDecimal referencePrice,       // fallback when the live feed is unavailable
            @Positive BigDecimal marketMakerQuantity   // market maker size at the best level
    ) {
        public Instrument toInstrument() {
            return new Instrument(symbol, tickSize, lotSize,
                    new RiskLimits(maxOrderQuantity, maxOrderNotional, priceBandPercent));
        }
    }

    public record Cors(List<String> allowedOrigins) {
        public Cors {
            allowedOrigins = allowedOrigins == null ? List.of() : allowedOrigins;
        }
    }
}
