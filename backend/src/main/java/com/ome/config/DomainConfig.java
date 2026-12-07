package com.ome.config;

import com.ome.domain.InstrumentRegistry;
import com.ome.validation.OrderValidator;
import com.ome.validation.RiskChecker;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Instruments and pre-trade checks. */
@Configuration
public class DomainConfig {

    @Bean
    public InstrumentRegistry instrumentRegistry(OmeProperties properties) {
        // Phase 6: instruments move to the database (seeded by a Flyway migration).
        return new InstrumentRegistry(properties.instruments().stream()
                .map(OmeProperties.InstrumentConfig::toInstrument)
                .toList());
    }

    @Bean
    public OrderValidator orderValidator(InstrumentRegistry instrumentRegistry) {
        return new OrderValidator(instrumentRegistry);
    }

    @Bean
    public RiskChecker riskChecker() {
        return new RiskChecker();
    }
}
