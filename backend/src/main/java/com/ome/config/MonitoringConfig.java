package com.ome.config;

import com.ome.monitoring.EngineEventMetrics;
import com.ome.monitoring.EngineGauges;
import com.ome.monitoring.EngineHealthIndicator;
import com.ome.monitoring.MicrometerSequencerMetrics;
import com.ome.persistence.ProjectionWriter;
import com.ome.recovery.RecoveryService;
import com.ome.sequencer.SequencerManager;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Prometheus metrics (at /actuator/prometheus) and the "engine" health component. */
@Configuration
public class MonitoringConfig {

    @Bean
    public MicrometerSequencerMetrics sequencerMetrics(MeterRegistry registry, SequencerManager sequencers) {
        MicrometerSequencerMetrics metrics = new MicrometerSequencerMetrics(registry, sequencers.symbols());
        sequencers.setMetrics(metrics);
        return metrics;
    }

    @Bean
    public EngineEventMetrics engineEventMetrics(MeterRegistry registry) {
        return new EngineEventMetrics(registry); // registered as an engine listener by EngineLifecycle
    }

    @Bean
    public EngineGauges engineGauges(SequencerManager sequencers, ProjectionWriter projection, RecoveryService recovery) {
        return new EngineGauges(sequencers, projection, recovery);
    }

    @Bean(name = "engine")
    public EngineHealthIndicator engineHealthIndicator(SequencerManager sequencers, ProjectionWriter projection,
                                                       OmeProperties properties) {
        long limit = (long) (properties.persistence().projectionQueueCapacity() * 0.9);
        return new EngineHealthIndicator(sequencers, projection, limit);
    }
}
