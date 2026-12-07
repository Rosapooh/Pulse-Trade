package com.ome.monitoring;

import com.ome.sequencer.OrderCommand;
import com.ome.sequencer.SequencerMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Per-command stage timings from the engine thread:
 * <pre>
 * ome_sequencer_journal_seconds{symbol,command}    write-ahead journal INSERT
 * ome_engine_match_seconds{symbol,command}         matching itself
 * ome_sequencer_listeners_seconds{symbol,command}  read models + publishers
 * ome_sequencer_journal_failures_total{symbol}     rejected because the journal write failed
 * </pre>
 * Meters are cached per (symbol, command) so the hot path does no registry lookups.
 * Journal and match timers publish histograms, so Prometheus can compute p99 across instances.
 */
public class MicrometerSequencerMetrics implements SequencerMetrics {

    private record Stages(Timer journal, Timer match, Timer listeners) {
    }

    private final MeterRegistry registry;
    private final Map<String, Stages> stages = new ConcurrentHashMap<>();
    private final Map<String, Counter> journalFailures = new ConcurrentHashMap<>();

    public MicrometerSequencerMetrics(MeterRegistry registry, Collection<String> symbols) {
        this.registry = registry;
        // Register failure counters at 0 up front: an alert on a series that doesn't exist yet
        // is silently blind (and a typo in the alert would look exactly the same).
        symbols.forEach(this::failureCounter);
    }

    @Override
    public void commandProcessed(String symbol, OrderCommand command, long journalNanos, long engineNanos,
                                 long listenerNanos) {
        String type = command instanceof OrderCommand.Place ? "place" : "cancel";
        Stages s = stages.computeIfAbsent(symbol + '|' + type, k -> create(symbol, type));
        s.journal().record(journalNanos, TimeUnit.NANOSECONDS);
        s.match().record(engineNanos, TimeUnit.NANOSECONDS);
        s.listeners().record(listenerNanos, TimeUnit.NANOSECONDS);
    }

    @Override
    public void journalFailed(String symbol) {
        failureCounter(symbol).increment();
    }

    private Counter failureCounter(String symbol) {
        return journalFailures.computeIfAbsent(symbol, s -> Counter.builder("ome.sequencer.journal.failures")
                .description("Commands rejected because the write-ahead journal write failed")
                .tag("symbol", s)
                .register(registry));
    }

    private Stages create(String symbol, String type) {
        return new Stages(
                histogram("ome.sequencer.journal", "Write-ahead journal write per command", symbol, type),
                histogram("ome.engine.match", "Matching engine time per command", symbol, type),
                Timer.builder("ome.sequencer.listeners")
                        .description("Read models and publishers per command")
                        .tags("symbol", symbol, "command", type)
                        .register(registry));
    }

    private Timer histogram(String name, String description, String symbol, String type) {
        return Timer.builder(name)
                .description(description)
                .tags("symbol", symbol, "command", type)
                .publishPercentileHistogram()
                .minimumExpectedValue(Duration.ofNanos(500))
                .maximumExpectedValue(Duration.ofSeconds(1))
                .register(registry);
    }
}
