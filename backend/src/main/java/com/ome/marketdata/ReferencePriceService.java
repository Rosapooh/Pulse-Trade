package com.ome.marketdata;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Keeps the latest real-world price per instrument.
 *
 * <ul>
 *   <li>Polls the live source on a schedule (one background thread).</li>
 *   <li>If a fetch fails, keeps the last good price and marks it stale after {@code staleAfter}.</li>
 *   <li>Before the first successful fetch (offline, feed disabled), uses the configured fallback.</li>
 * </ul>
 * Listeners are notified after every refresh (e.g. to push the price to browsers).
 */
public class ReferencePriceService {

    private static final Logger log = LoggerFactory.getLogger(ReferencePriceService.class);

    private final ReferencePriceSource source; // null = live feed disabled
    private final Collection<String> symbols;
    private final Map<String, BigDecimal> fallbacks;
    private final Duration staleAfter;
    private final Clock clock;
    private final Map<String, ReferencePrice> live = new ConcurrentHashMap<>();
    private final List<Consumer<ReferencePrice>> listeners = new CopyOnWriteArrayList<>();
    private ScheduledExecutorService scheduler;

    public ReferencePriceService(ReferencePriceSource source, Collection<String> symbols,
                                 Map<String, BigDecimal> fallbacks, Duration staleAfter, Clock clock) {
        this.source = source;
        this.symbols = List.copyOf(symbols);
        this.fallbacks = Map.copyOf(fallbacks);
        this.staleAfter = staleAfter;
        this.clock = clock;
    }

    /** The current reference price: live if we've ever had one, else the configured fallback. */
    public Optional<ReferencePrice> current(String symbol) {
        ReferencePrice last = live.get(symbol);
        if (last != null) {
            boolean stale = Duration.between(last.timestamp(), clock.instant()).compareTo(staleAfter) > 0;
            return Optional.of(stale ? new ReferencePrice(symbol, last.price(), last.source(), last.timestamp(), true) : last);
        }
        BigDecimal fallback = fallbacks.get(symbol);
        return fallback == null ? Optional.empty()
                : Optional.of(new ReferencePrice(symbol, fallback, "configured", clock.instant(), source != null));
    }

    /** Fetches every symbol once and notifies listeners. Never throws. */
    public void refresh() {
        for (String symbol : symbols) {
            if (source != null) {
                Optional<BigDecimal> price = source.fetch(symbol);
                if (price.isPresent()) {
                    boolean first = !live.containsKey(symbol);
                    live.put(symbol, new ReferencePrice(symbol, price.get(), source.name(), clock.instant(), false));
                    if (first) {
                        log.info("Live reference price for {}: {} ({})", symbol, price.get(), source.name());
                    }
                }
            }
            current(symbol).ifPresent(this::notifyListeners);
        }
    }

    public void addListener(Consumer<ReferencePrice> listener) {
        listeners.add(listener);
    }

    /** Starts polling: one refresh immediately, then every {@code interval}. */
    public synchronized void start(Duration interval) {
        if (scheduler != null) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ome-reference-prices");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(this::refresh, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    public synchronized void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    private void notifyListeners(ReferencePrice price) {
        for (Consumer<ReferencePrice> l : listeners) {
            try {
                l.accept(price);
            } catch (RuntimeException e) {
                log.warn("Reference price listener failed", e);
            }
        }
    }
}
