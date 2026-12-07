package com.ome.config;

import com.ome.domain.InstrumentRegistry;
import com.ome.engine.EngineRegistry;
import com.ome.persistence.JdbcCommandJournal;
import com.ome.sequencer.SequencerManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Wires the plain-Java engine and sequencers into Spring. The engine packages themselves
 * have no Spring dependency; this is the only place they meet the framework.
 * Startup recovery and shutdown ordering live in {@link PersistenceConfig.EngineLifecycle}.
 */
@Configuration
public class EngineConfig {

    private static final Logger log = LoggerFactory.getLogger(EngineConfig.class);

    @Bean
    public EngineRegistry engineRegistry(InstrumentRegistry instruments, Clock clock) {
        return new EngineRegistry(instruments.symbols(), clock::millis);
    }

    @Bean
    public SequencerManager sequencerManager(EngineRegistry registry, JdbcCommandJournal journal,
                                             OmeProperties properties, Clock clock) {
        SequencerManager manager = new SequencerManager(registry, properties.engine().queueCapacity(),
                journal, clock::millis);
        log.info("Created engine sequencers for {} (queue capacity {}, journaled)",
                manager.symbols(), properties.engine().queueCapacity());
        return manager;
    }
}
