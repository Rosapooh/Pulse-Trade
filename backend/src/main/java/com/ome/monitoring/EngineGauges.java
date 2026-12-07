package com.ome.monitoring;

import com.ome.persistence.ProjectionWriter;
import com.ome.recovery.RecoveryService;
import com.ome.sequencer.SequencerManager;
import com.ome.sequencer.SymbolSequencer;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

/**
 * State read on scrape (no hot-path cost):
 * <pre>
 * ome_sequencer_queue_size{symbol}        commands waiting; sustained growth = engine can't keep up
 * ome_sequencer_commands_total{symbol}    commands processed (= journal sequence)
 * ome_projection_lag                      history writes not yet in the database
 * ome_recovery_replayed_commands{symbol}  journal entries replayed at the last startup
 * </pre>
 */
public class EngineGauges implements MeterBinder {

    private final SequencerManager sequencers;
    private final ProjectionWriter projection;
    private final RecoveryService recovery;

    public EngineGauges(SequencerManager sequencers, ProjectionWriter projection, RecoveryService recovery) {
        this.sequencers = sequencers;
        this.projection = projection;
        this.recovery = recovery;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        for (String symbol : sequencers.symbols()) {
            SymbolSequencer s = sequencers.sequencer(symbol);
            Gauge.builder("ome.sequencer.queue.size", s, SymbolSequencer::queueSize)
                    .description("Commands waiting for the engine thread")
                    .tag("symbol", symbol)
                    .register(registry);
            FunctionCounter.builder("ome.sequencer.commands", s, SymbolSequencer::processedCount)
                    .description("Commands processed by the engine (journal sequence)")
                    .tag("symbol", symbol)
                    .register(registry);
            Gauge.builder("ome.recovery.replayed.commands", recovery, r -> r.lastResults().stream()
                            .filter(x -> x.symbol().equals(symbol)).mapToLong(RecoveryService.Result::replayed).sum())
                    .description("Journal entries replayed at the last startup")
                    .tag("symbol", symbol)
                    .register(registry);
        }
        Gauge.builder("ome.projection.lag", projection, ProjectionWriter::lag)
                .description("Order/trade history changes not yet written to the database")
                .register(registry);
    }
}
