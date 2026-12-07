package com.ome.config;

import com.ome.api.mapper.DtoMapper;
import com.ome.domain.InstrumentRegistry;
import com.ome.marketdata.CoinbasePriceSource;
import com.ome.marketdata.ReferencePriceService;
import com.ome.marketdata.ReferencePriceSource;
import com.ome.marketmaker.MarketMaker;
import com.ome.service.OrderService;
import com.ome.store.OrderStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;

/** Real-world reference prices and the built-in market maker. */
@Configuration
public class MarketDataConfig {

    private static final Logger log = LoggerFactory.getLogger(MarketDataConfig.class);
    public static final String REFERENCE_TOPIC = "/topic/reference.";

    @Bean
    public ReferencePriceService referencePriceService(OmeProperties properties, InstrumentRegistry instruments,
                                                       SimpMessageSendingOperations messaging, DtoMapper mapper,
                                                       Clock clock) {
        OmeProperties.ReferencePrices cfg = properties.referencePrices();
        ReferencePriceSource source = switch (cfg.provider()) {
            case "coinbase" -> new CoinbasePriceSource(cfg.url(), cfg.timeout());
            case "none" -> null;
            default -> throw new IllegalArgumentException("Unknown ome.reference-prices.provider: " + cfg.provider());
        };
        Map<String, BigDecimal> fallbacks = new HashMap<>();
        properties.instruments().forEach(i -> {
            if (i.referencePrice() != null) {
                fallbacks.put(i.symbol(), i.referencePrice());
            }
        });
        ReferencePriceService service = new ReferencePriceService(source, instruments.symbols(), fallbacks,
                cfg.staleAfter(), clock);
        // Push every refresh to browsers (ticker "index price", order form price range).
        service.addListener(price -> messaging.convertAndSend(REFERENCE_TOPIC + price.symbol(), mapper.toResponse(price)));
        log.info("Reference prices: provider={}, fallbacks={}", cfg.provider(), fallbacks);
        return service;
    }

    @Bean
    public MarketMaker marketMaker(OmeProperties properties, InstrumentRegistry instruments,
                                   ReferencePriceService referencePrices, OrderService orderService, OrderStore orderStore) {
        OmeProperties.MarketMaker cfg = properties.marketMaker();
        Map<String, BigDecimal> sizes = new HashMap<>();
        properties.instruments().forEach(i -> {
            if (i.marketMakerQuantity() != null) {
                sizes.put(i.symbol(), i.marketMakerQuantity());
            }
        });
        return new MarketMaker(new MarketMaker.Settings(cfg.account(), cfg.levels(), cfg.spreadBps(), cfg.stepBps(), sizes),
                instruments, referencePrices, orderService, orderStore);
    }

    /** Starts polling and quoting once the app is fully up (after recovery); stops both on shutdown. */
    @Bean
    public MarketActivity marketActivity(ReferencePriceService referencePrices, MarketMaker marketMaker,
                                         OmeProperties properties) {
        return new MarketActivity(referencePrices, marketMaker, properties);
    }

    public static final class MarketActivity implements DisposableBean {
        private final ReferencePriceService referencePrices;
        private final MarketMaker marketMaker;
        private final OmeProperties properties;

        MarketActivity(ReferencePriceService referencePrices, MarketMaker marketMaker, OmeProperties properties) {
            this.referencePrices = referencePrices;
            this.marketMaker = marketMaker;
            this.properties = properties;
        }

        @EventListener(ApplicationReadyEvent.class)
        public void start() {
            referencePrices.start(properties.referencePrices().refreshInterval());
            if (properties.marketMaker().enabled()) {
                marketMaker.start(properties.marketMaker().refreshInterval());
            }
        }

        @Override
        public void destroy() {
            marketMaker.stop(); // stop quoting before the engine drains (EngineLifecycle)
            referencePrices.stop();
        }
    }
}
