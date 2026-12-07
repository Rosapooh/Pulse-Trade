package com.ome.recovery;

import com.ome.engine.MatchResult;
import com.ome.engine.model.Order;
import com.ome.persistence.ProjectionWriter;
import com.ome.persistence.SnapshotRepository;
import com.ome.sequencer.EngineListener;
import com.ome.sequencer.OrderCommand;
import com.ome.sequencer.SequencerManager;
import com.ome.sequencer.SymbolSequencer;
import com.ome.store.OrderStore;
import com.ome.store.OrderView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Takes a snapshot of a symbol every {@code interval} commands.
 *
 * <p>The snapshot is <b>captured on the engine thread</b> (as a query queued right behind the
 * command that crossed the interval), so the book, trade counter, sequence and order views are
 * mutually consistent. Serializing and saving it happens on a separate thread, after the
 * projection writer has persisted everything up to that point.
 *
 * <p>A failed or skipped snapshot is harmless: recovery just replays more of the journal.
 */
public class SnapshotService implements EngineListener {

    private static final Logger log = LoggerFactory.getLogger(SnapshotService.class);

    private final SequencerManager sequencers;
    private final OrderStore orderStore;
    private final SnapshotRepository repository;
    private final ProjectionWriter projection;
    private final long interval;
    private final int keep;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ome-snapshot-writer");
        t.setDaemon(true);
        return t;
    });

    public SnapshotService(SequencerManager sequencers, OrderStore orderStore, SnapshotRepository repository,
                           ProjectionWriter projection,
                           long interval, int keep) {
        this.sequencers = sequencers;
        this.orderStore = orderStore;
        this.repository = repository;
        this.projection = projection;
        this.interval = interval;
        this.keep = keep;
    }

    @Override
    public void onProcessed(OrderCommand command, MatchResult result) {
        SymbolSequencer sequencer = sequencers.sequencer(command.symbol());
        if (sequencer.processedCount() % interval == 0) {
            snapshot(command.symbol());
        }
    }

    /** Captures a snapshot on the engine thread and saves it asynchronously. */
    public CompletableFuture<Void> snapshot(String symbol) {
        SymbolSequencer sequencer = sequencers.sequencer(symbol);
        return sequencer.query(engine -> {
                    List<OrderView> views = new ArrayList<>();
                    for (Order o : engine.book().restingOrders()) {
                        views.add(orderStore.find(o.orderId()).orElseThrow(() ->
                                new IllegalStateException("No view for resting order " + o.orderId())));
                    }
                    return new EngineSnapshot(symbol, sequencer.processedCount(), engine.lastTradeId(),
                            engine.lastTradePrice(), views);
                })
                .thenAcceptAsync(s -> {
                    // Everything up to the snapshot must be in the orders/trades tables first:
                    // recovery replays only *after* the snapshot, so it could not repair older rows.
                    if (!projection.flush(Duration.ofSeconds(30))) {
                        throw new IllegalStateException("projection not caught up");
                    }
                    repository.save(s, keep);
                    log.info("Saved snapshot {} @ seq {} ({} resting orders)", symbol, s.sequence(), s.restingOrders().size());
                }, writer)
                .exceptionally(e -> {
                    log.warn("Snapshot of {} skipped: {}", symbol, e.getMessage());
                    return null;
                });
    }

    public void close(Duration timeout) {
        writer.shutdown();
        try {
            writer.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
