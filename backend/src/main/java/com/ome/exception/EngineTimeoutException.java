package com.ome.exception;

/**
 * The engine did not answer in time. The command may still be processed afterwards, so
 * clients should query the order's state rather than blindly resubmitting.
 */
public class EngineTimeoutException extends RuntimeException {

    public EngineTimeoutException(String symbol) {
        super("Matching engine for " + symbol + " did not respond in time");
    }
}
