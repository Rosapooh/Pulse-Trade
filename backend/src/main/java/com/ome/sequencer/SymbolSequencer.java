package com.ome.sequencer;

import com.ome.engine.MatchResult;
import com.ome.engine.MatchingEngine;
import com.ome.engine.book.OrderBookSnapshot;
import com.ome.engine.model.Order;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Owns one {@link MatchingEngine} and the single thread allowed to touch it.
 *
 * <ul>
 *   <li><b>Ordering:</b> commands run strictly in the order they were accepted.</li>
 *   <li><b>No locks:</b> only the engine thread reads or writes engine state; queries are
 *       run on the same thread, so they always see a consistent book.</li>
 *   <li><b>Backpressure:</b> the queue is bounded; when it is full, submits fail fast with
 *       {@link SequencerRejectedException.Reason#QUEUE_FULL} instead of growing memory.</li>
 *   <li><b>Fault isolation:</b> an exception from the engine fails only that command's future;
 *       an exception from a listener is logged. The thread keeps running either way.</li>
 * </ul>
 *
 * <p>For each command: journal (write-ahead) → engine → listeners → future completed. So when a
 * caller sees the result, the command is durable and every listener has already seen it.
 *
 * <p><b>Note:</b> returned futures are completed on the engine thread. Callers must not
 * attach slow non-async stages ({@code thenApply}, ...) to them; use {@code join()} or the
 * {@code *Async} variants.
 */
public final class SymbolSequencer {

    private static final Logger log = LoggerFactory.getLogger(SymbolSequencer.class);

    private final String symbol;
    private final MatchingEngine engine;
    private final CommandJournal journal;
    private final LongSupplier clock;
    private final ThreadPoolExecutor executor;
    private final List<EngineListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicLong processed = new AtomicLong();
    private volatile Thread engineThread;
    private volatile SequencerMetrics metrics = SequencerMetrics.NONE;

    public SymbolSequencer(MatchingEngine engine, int queueCapacity) {
        this(engine, queueCapacity, CommandJournal.NONE, System::currentTimeMillis);
    }

    /**
     * @param journal write-ahead journal, called before each command is applied
     * @param clock   source of command timestamps (journaled, then used by the engine)
     */
    public SymbolSequencer(MatchingEngine engine, int queueCapacity, CommandJournal journal, LongSupplier clock) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.symbol = engine.symbol();
        if (queueCapacity <= 0) {
            throw new IllegalArgumentException("queueCapacity must be > 0");
        }
        this.executor = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                runnable -> {
                    Thread t = new Thread(runnable, "ome-engine-" + symbol);
                    t.setDaemon(false);
                    engineThread = t;
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
        this.executor.prestartCoreThread();
    }

    public void addListener(EngineListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /** Queues a command. The future completes with the engine's result once processed. */
    public CompletableFuture<MatchResult> submit(OrderCommand command) {
        Objects.requireNonNull(command, "command");
        if (!symbol.equals(command.symbol())) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "Command for " + command.symbol() + " sent to sequencer for " + symbol));
        }
        CompletableFuture<MatchResult> future = new CompletableFuture<>();
        execute(future, () -> {
            SequencedCommand sequenced = new SequencedCommand(processed.get() + 1, clock.getAsLong(), command);
            long t0 = System.nanoTime();
            try {
                journal.append(sequenced);      // throws → command rejected, engine untouched
            } catch (RuntimeException e) {
                metrics.journalFailed(symbol);
                throw e;
            }
            long t1 = System.nanoTime();
            processed.set(sequenced.sequence()); // journaled ⇒ part of history, even if the engine throws
            MatchResult result = apply(sequenced);
            long t2 = System.nanoTime();
            notifyListeners(listeners, command, result);
            long t3 = System.nanoTime();
            metrics.commandProcessed(symbol, command, t1 - t0, t2 - t1, t3 - t2);
            future.complete(result);
        });
        return future;
    }

    /** Installs timing metrics (call before traffic starts). */
    public void setMetrics(SequencerMetrics metrics) {
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    /**
     * Re-applies journaled commands on the engine thread (startup recovery). Nothing is
     * journaled again, and only {@code replayListeners} are notified (not the live listeners,
     * so clients don't receive replayed WebSocket messages).
     *
     * @return the sequence of the last command applied
     * @throws IllegalStateException (in the future) on a sequence gap
     */
    public CompletableFuture<Long> replay(List<SequencedCommand> commands, List<EngineListener> replayListeners) {
        CompletableFuture<Long> future = new CompletableFuture<>();
        execute(future, () -> {
            for (SequencedCommand c : commands) {
                long expected = processed.get() + 1;
                if (c.sequence() != expected) {
                    throw new IllegalStateException("Journal gap for " + symbol + ": expected seq "
                            + expected + " but got " + c.sequence());
                }
                processed.set(c.sequence());
                MatchResult result;
                try {
                    result = apply(c);
                } catch (RuntimeException e) {
                    // The original run failed the same way (deterministic); it changed nothing.
                    log.warn("Replayed command {} failed as it did originally: {}", c, e.getMessage());
                    continue;
                }
                notifyListeners(replayListeners, c.command(), result);
            }
            future.complete(processed.get());
        });
        return future;
    }

    /**
     * Loads a snapshot into the (fresh) engine on the engine thread and sets the sequence to
     * the snapshot's, so replay continues from {@code sequence + 1}.
     */
    public CompletableFuture<Void> restore(long sequence, List<Order> restingOrders, long lastTradeId, Long lastTradePrice) {
        CompletableFuture<Void> future = new CompletableFuture<>();
        execute(future, () -> {
            if (processed.get() != 0) {
                throw new IllegalStateException("Cannot restore " + symbol + " after commands were processed");
            }
            engine.restore(restingOrders, lastTradeId, lastTradePrice);
            processed.set(sequence);
            future.complete(null);
        });
        return future;
    }

    /**
     * Runs a <b>read-only</b> function against the engine on the engine thread, in sequence
     * with commands. The function must not modify engine state.
     */
    public <T> CompletableFuture<T> query(Function<MatchingEngine, T> reader) {
        Objects.requireNonNull(reader, "reader");
        CompletableFuture<T> future = new CompletableFuture<>();
        execute(future, () -> future.complete(reader.apply(engine)));
        return future;
    }

    public CompletableFuture<OrderBookSnapshot> snapshot(int depth) {
        return query(e -> e.snapshot(depth));
    }

    private MatchResult apply(SequencedCommand sequenced) {
        long ts = sequenced.timestamp();
        return switch (sequenced.command()) {
            case OrderCommand.Place p -> engine.process(p.order(), ts);
            case OrderCommand.Cancel c -> engine.cancel(c.orderId(), ts);
        };
    }

    private void notifyListeners(List<EngineListener> targets, OrderCommand command, MatchResult result) {
        for (EngineListener listener : targets) {
            try {
                listener.onProcessed(command, result);
            } catch (RuntimeException e) {
                log.error("Engine listener {} failed for {} on {}", listener, command, symbol, e);
            }
        }
    }

    private void execute(CompletableFuture<?> future, Runnable task) {
        try {
            executor.execute(() -> {
                try {
                    task.run();
                } catch (Throwable t) {
                    // Engine or query failure: fail this request only, keep the thread alive.
                    if (!future.completeExceptionally(t)) {
                        log.error("Unexpected failure after completion on {}", symbol, t);
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            SequencerRejectedException.Reason reason = executor.isShutdown()
                    ? SequencerRejectedException.Reason.SHUT_DOWN
                    : SequencerRejectedException.Reason.QUEUE_FULL;
            future.completeExceptionally(new SequencerRejectedException(reason, symbol));
        }
    }

    /**
     * Stops accepting commands, processes everything already queued, then stops the thread.
     *
     * @return {@code true} if the queue drained within {@code timeout}
     */
    public boolean shutdown(Duration timeout) {
        executor.shutdown();
        try {
            boolean drained = executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!drained) {
                log.warn("Sequencer {} did not drain within {}; forcing stop", symbol, timeout);
                executor.shutdownNow();
            }
            return drained;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
            return false;
        }
    }

    public boolean isShutdown() {
        return executor.isShutdown();
    }

    /** Commands waiting to be processed (for metrics). */
    public int queueSize() {
        return executor.getQueue().size();
    }

    /** Commands processed since start (for metrics). */
    public long processedCount() {
        return processed.get();
    }

    public String symbol() {
        return symbol;
    }

    /** True if the caller is this sequencer's engine thread. */
    public boolean isEngineThread() {
        return Thread.currentThread() == engineThread;
    }
}
