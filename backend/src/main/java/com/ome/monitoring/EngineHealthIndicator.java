package com.ome.monitoring;

import com.ome.persistence.ProjectionWriter;
import com.ome.sequencer.SequencerManager;
import com.ome.sequencer.SymbolSequencer;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code /actuator/health} component "engine":
 * <ul>
 *   <li>DOWN if any symbol's sequencer has stopped (orders for it would be refused);</li>
 *   <li>DOWN if the history writer is close to its queue capacity, because the engine is about to
 *       block on it (usually the database is down);</li>
 *   <li>otherwise UP, with per-symbol queue size and processed count as details.</li>
 * </ul>
 * A load balancer or Kubernetes probe can use this to stop routing to an unhealthy instance.
 */
public class EngineHealthIndicator implements HealthIndicator {

    private final SequencerManager sequencers;
    private final ProjectionWriter projection;
    private final long projectionLagLimit;

    /** @param projectionLagLimit lag at which the instance is reported DOWN (e.g. 90% of the queue capacity) */
    public EngineHealthIndicator(SequencerManager sequencers, ProjectionWriter projection, long projectionLagLimit) {
        this.sequencers = sequencers;
        this.projection = projection;
        this.projectionLagLimit = projectionLagLimit;
    }

    @Override
    public Health health() {
        Map<String, Object> symbols = new LinkedHashMap<>();
        boolean allRunning = true;
        for (String symbol : sequencers.symbols()) {
            SymbolSequencer s = sequencers.sequencer(symbol);
            boolean running = !s.isShutdown();
            allRunning &= running;
            symbols.put(symbol, Map.of("running", running, "queueSize", s.queueSize(), "processed", s.processedCount()));
        }
        long lag = projection.lag();
        Health.Builder health = allRunning && lag < projectionLagLimit ? Health.up() : Health.down();
        health.withDetail("symbols", symbols).withDetail("projectionLag", lag);
        if (!allRunning) {
            health.withDetail("reason", "a symbol's sequencer is stopped");
        } else if (lag >= projectionLagLimit) {
            health.withDetail("reason", "history writer is falling behind (is the database down?)");
        }
        return health.build();
    }
}
