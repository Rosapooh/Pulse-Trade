package com.ome.engine.book;

/** Immutable aggregated view of one price level (L2 market data). */
public record LevelView(long price, long quantity, int orderCount) {
}
