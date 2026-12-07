package com.ome.exception;

public class InstrumentNotFoundException extends RuntimeException {

    private final String symbol;

    public InstrumentNotFoundException(String symbol) {
        super("Unknown instrument: " + symbol);
        this.symbol = symbol;
    }

    public String symbol() {
        return symbol;
    }
}
