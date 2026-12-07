package com.ome.engine.model;

public enum OrderType {
    /** Executes at the given price or better; any remainder rests on the book (if GTC). */
    LIMIT,
    /** Executes against available liquidity at any price; a remainder never rests. */
    MARKET
}
