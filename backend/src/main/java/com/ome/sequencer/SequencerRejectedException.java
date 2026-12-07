package com.ome.sequencer;

/** A command was not accepted for processing; the engine state is unchanged. */
public class SequencerRejectedException extends RuntimeException {

    public enum Reason {
        /** The symbol's queue is full (backpressure). The caller may retry later. */
        QUEUE_FULL,
        /** The sequencer is shutting down or stopped. */
        SHUT_DOWN,
        /** No sequencer exists for the requested symbol. */
        UNKNOWN_SYMBOL
    }

    private final Reason reason;
    private final String symbol;

    public SequencerRejectedException(Reason reason, String symbol) {
        super(reason + " for symbol " + symbol);
        this.reason = reason;
        this.symbol = symbol;
    }

    public Reason reason() {
        return reason;
    }

    public String symbol() {
        return symbol;
    }
}
