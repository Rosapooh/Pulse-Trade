package com.ome.engine;

import com.ome.engine.util.IdGenerator;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * One {@link MatchingEngine} per symbol. The set of symbols is fixed at construction.
 *
 * <p>Each engine has its <b>own</b> trade id sequence, so trade ids are unique per symbol
 * (identify a trade by symbol + tradeId). A sequence shared across symbols would make ids
 * depend on how the symbol threads interleave, so replaying the journal could not reproduce them.
 */
public final class EngineRegistry {

    private final Map<String, MatchingEngine> engines;

    public EngineRegistry(Collection<String> symbols, LongSupplier clock) {
        Map<String, MatchingEngine> map = new LinkedHashMap<>();
        for (String symbol : symbols) {
            if (map.put(symbol, new MatchingEngine(symbol, new IdGenerator(), clock)) != null) {
                throw new IllegalArgumentException("Duplicate symbol: " + symbol);
            }
        }
        this.engines = Collections.unmodifiableMap(map);
    }

    public EngineRegistry(Collection<String> symbols) {
        this(symbols, System::currentTimeMillis);
    }

    public Optional<MatchingEngine> find(String symbol) {
        return Optional.ofNullable(engines.get(symbol));
    }

    public MatchingEngine get(String symbol) {
        MatchingEngine engine = engines.get(symbol);
        if (engine == null) {
            throw new IllegalArgumentException("Unknown symbol: " + symbol);
        }
        return engine;
    }

    public Collection<String> symbols() {
        return engines.keySet();
    }
}
