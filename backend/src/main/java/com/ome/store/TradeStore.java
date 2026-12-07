package com.ome.store;

import com.ome.engine.MatchResult;
import com.ome.engine.model.Trade;
import com.ome.sequencer.EngineListener;
import com.ome.sequencer.OrderCommand;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps the most recent trades per symbol in a bounded buffer (the public trade tape).
 * Preloaded from the database at startup; full history lives in the {@code trades} table.
 */
public class TradeStore implements EngineListener {

    private final int capacityPerSymbol;
    private final Map<String, Deque<Trade>> trades = new ConcurrentHashMap<>();

    public TradeStore(int capacityPerSymbol) {
        if (capacityPerSymbol <= 0) {
            throw new IllegalArgumentException("capacityPerSymbol must be > 0");
        }
        this.capacityPerSymbol = capacityPerSymbol;
    }

    @Override
    public void onProcessed(OrderCommand command, MatchResult result) {
        List<Trade> newTrades = result.trades();
        if (newTrades.isEmpty()) {
            return;
        }
        Deque<Trade> buffer = trades.computeIfAbsent(command.symbol(), k -> new ArrayDeque<>());
        synchronized (buffer) {
            for (Trade t : newTrades) {
                buffer.addFirst(t);
                if (buffer.size() > capacityPerSymbol) {
                    buffer.removeLast();
                }
            }
        }
    }

    /** Replaces a symbol's buffer with trades loaded from the database (newest first). Startup only. */
    public void preload(String symbol, List<Trade> newestFirst) {
        Deque<Trade> buffer = new ArrayDeque<>();
        for (Trade t : newestFirst) {
            if (buffer.size() >= capacityPerSymbol) {
                break;
            }
            buffer.addLast(t);
        }
        trades.put(symbol, buffer);
    }

    public int capacityPerSymbol() {
        return capacityPerSymbol;
    }

    /** Most recent trades for a symbol, newest first. */
    public List<Trade> recent(String symbol, int limit) {
        Deque<Trade> buffer = trades.get(symbol);
        if (buffer == null) {
            return List.of();
        }
        synchronized (buffer) {
            List<Trade> out = new ArrayList<>(Math.min(limit, buffer.size()));
            Iterator<Trade> it = buffer.iterator();
            while (it.hasNext() && out.size() < limit) {
                out.add(it.next());
            }
            return out;
        }
    }
}
