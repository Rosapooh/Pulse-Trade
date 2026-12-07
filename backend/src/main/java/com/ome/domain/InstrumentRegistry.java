package com.ome.domain;

import com.ome.exception.InstrumentNotFoundException;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * All configured instruments, plus their trading status. Thread-safe: the instrument set is
 * fixed at startup; halting/resuming may happen at any time (e.g. from an admin endpoint).
 */
public final class InstrumentRegistry {

    private final Map<String, Instrument> instruments;
    private final Set<String> halted = ConcurrentHashMap.newKeySet();

    public InstrumentRegistry(Collection<Instrument> instruments) {
        Map<String, Instrument> map = new LinkedHashMap<>();
        for (Instrument i : instruments) {
            if (map.put(i.symbol(), i) != null) {
                throw new IllegalArgumentException("Duplicate instrument: " + i.symbol());
            }
        }
        this.instruments = Collections.unmodifiableMap(map);
    }

    public Optional<Instrument> find(String symbol) {
        return Optional.ofNullable(symbol == null ? null : instruments.get(symbol));
    }

    /** @throws InstrumentNotFoundException if the symbol is not configured */
    public Instrument get(String symbol) {
        return find(symbol).orElseThrow(() -> new InstrumentNotFoundException(symbol));
    }

    public InstrumentStatus status(String symbol) {
        get(symbol);
        return halted.contains(symbol) ? InstrumentStatus.HALTED : InstrumentStatus.ACTIVE;
    }

    public boolean isActive(String symbol) {
        return instruments.containsKey(symbol) && !halted.contains(symbol);
    }

    /** Stops new orders for the symbol. Resting orders stay on the book and can still be cancelled. */
    public void halt(String symbol) {
        get(symbol);
        halted.add(symbol);
    }

    public void resume(String symbol) {
        get(symbol);
        halted.remove(symbol);
    }

    public Collection<Instrument> all() {
        return instruments.values();
    }

    public Collection<String> symbols() {
        return instruments.keySet();
    }
}
