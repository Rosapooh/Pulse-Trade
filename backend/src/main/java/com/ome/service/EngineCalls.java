package com.ome.service;

import com.ome.exception.EngineTimeoutException;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Blocks an HTTP thread on an engine future, with a timeout and unwrapped exceptions. */
final class EngineCalls {

    private final Duration timeout;

    EngineCalls(Duration timeout) {
        this.timeout = timeout;
    }

    <T> T await(CompletableFuture<T> future, String symbol) {
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(cause);
        } catch (TimeoutException e) {
            throw new EngineTimeoutException(symbol);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EngineTimeoutException(symbol);
        }
    }
}
