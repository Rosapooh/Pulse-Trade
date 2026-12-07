package com.ome.sequencer;

/**
 * Timing hook for the engine thread. The sequencer package stays framework-free; the Micrometer
 * implementation lives in {@code com.ome.monitoring}. Called on the engine thread, so
 * implementations must be cheap and non-blocking.
 */
public interface SequencerMetrics {

    SequencerMetrics NONE = new SequencerMetrics() {
        @Override
        public void commandProcessed(String symbol, OrderCommand command, long journalNanos, long engineNanos,
                                     long listenerNanos) {
        }

        @Override
        public void journalFailed(String symbol) {
        }
    };

    /** A command was journaled, applied and published; durations of each stage in nanoseconds. */
    void commandProcessed(String symbol, OrderCommand command, long journalNanos, long engineNanos, long listenerNanos);

    /** The journal write failed, so the command was rejected without touching the engine. */
    void journalFailed(String symbol);
}
