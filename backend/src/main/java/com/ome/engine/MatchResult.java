package com.ome.engine;

import com.ome.engine.event.EngineEvent;
import com.ome.engine.event.TradeExecutedEvent;
import com.ome.engine.model.Trade;

import java.util.List;

/** Ordered, immutable list of events produced by one engine command. */
public record MatchResult(List<EngineEvent> events) {

    public MatchResult {
        events = List.copyOf(events);
    }

    public List<Trade> trades() {
        return events.stream()
                .filter(TradeExecutedEvent.class::isInstance)
                .map(e -> ((TradeExecutedEvent) e).trade())
                .toList();
    }

    public <T extends EngineEvent> List<T> eventsOf(Class<T> type) {
        return events.stream().filter(type::isInstance).map(type::cast).toList();
    }
}
