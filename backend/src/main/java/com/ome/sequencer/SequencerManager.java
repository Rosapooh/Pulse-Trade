package com.ome.sequencer;

import com.ome.engine.EngineRegistry;
import com.ome.engine.MatchResult;
import com.ome.engine.book.OrderBookSnapshot;
import com.ome.engine.model.Order;

import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

/**
 * Routes commands to the right {@link SymbolSequencer}. Symbols are independent, so
 * different symbols match in parallel while each symbol stays strictly sequential.
 *
 * <p>This is the only entry point the service layer (Phase 5) uses to reach the engines.
 */
public final class SequencerManager {

    private final Map<String, SymbolSequencer> sequencers;

    public SequencerManager(EngineRegistry registry, int queueCapacity) {
        this(registry, queueCapacity, CommandJournal.NONE, System::currentTimeMillis);
    }

    public SequencerManager(EngineRegistry registry, int queueCapacity, CommandJournal journal, LongSupplier clock) {
        Map<String, SymbolSequencer> map = new LinkedHashMap<>();
        for (String symbol : registry.symbols()) {
            map.put(symbol, new SymbolSequencer(registry.get(symbol), queueCapacity, journal, clock));
        }
        this.sequencers = Collections.unmodifiableMap(map);
    }

    public CompletableFuture<MatchResult> submit(OrderCommand command) {
        SymbolSequencer sequencer = sequencers.get(command.symbol());
        if (sequencer == null) {
            return unknown(command.symbol());
        }
        return sequencer.submit(command);
    }

    public CompletableFuture<MatchResult> placeOrder(Order order) {
        return submit(new OrderCommand.Place(order));
    }

    public CompletableFuture<MatchResult> cancelOrder(String symbol, long orderId) {
        return submit(new OrderCommand.Cancel(symbol, orderId));
    }

    public CompletableFuture<OrderBookSnapshot> snapshot(String symbol, int depth) {
        SymbolSequencer sequencer = sequencers.get(symbol);
        return sequencer == null ? unknown(symbol) : sequencer.snapshot(depth);
    }

    public CompletableFuture<Long> lastTradePrice(String symbol) {
        SymbolSequencer sequencer = sequencers.get(symbol);
        return sequencer == null ? unknown(symbol) : sequencer.query(e -> e.lastTradePrice());
    }

    /** Installs timing metrics on every symbol's sequencer. */
    public void setMetrics(SequencerMetrics metrics) {
        sequencers.values().forEach(s -> s.setMetrics(metrics));
    }

    /** Registers a listener on every symbol's sequencer. */
    public void addListener(EngineListener listener) {
        sequencers.values().forEach(s -> s.addListener(listener));
    }

    public boolean supports(String symbol) {
        return sequencers.containsKey(symbol);
    }

    public Collection<String> symbols() {
        return sequencers.keySet();
    }

    public SymbolSequencer sequencer(String symbol) {
        return sequencers.get(symbol);
    }

    /** Drains and stops all sequencers. Returns {@code true} if all drained in time. */
    public boolean shutdown(Duration timeoutPerSymbol) {
        boolean allDrained = true;
        for (SymbolSequencer s : sequencers.values()) {
            allDrained &= s.shutdown(timeoutPerSymbol);
        }
        return allDrained;
    }

    private static <T> CompletableFuture<T> unknown(String symbol) {
        return CompletableFuture.failedFuture(
                new SequencerRejectedException(SequencerRejectedException.Reason.UNKNOWN_SYMBOL, symbol));
    }
}
