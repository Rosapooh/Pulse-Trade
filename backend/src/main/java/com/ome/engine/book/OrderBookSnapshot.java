package com.ome.engine.book;

import java.util.List;

/** Immutable depth snapshot. Bids are best (highest) first, asks are best (lowest) first. */
public record OrderBookSnapshot(String symbol, List<LevelView> bids, List<LevelView> asks) {

    public OrderBookSnapshot {
        bids = List.copyOf(bids);
        asks = List.copyOf(asks);
    }
}
