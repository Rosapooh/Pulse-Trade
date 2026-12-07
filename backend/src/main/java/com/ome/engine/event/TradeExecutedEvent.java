package com.ome.engine.event;

import com.ome.engine.model.Trade;

public record TradeExecutedEvent(Trade trade) implements EngineEvent {

    @Override
    public String symbol() {
        return trade.symbol();
    }

    @Override
    public long timestamp() {
        return trade.timestamp();
    }
}
