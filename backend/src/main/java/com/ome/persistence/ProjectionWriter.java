package com.ome.persistence;

import com.ome.engine.MatchResult;
import com.ome.engine.model.Trade;
import com.ome.sequencer.EngineListener;
import com.ome.sequencer.OrderCommand;
import com.ome.store.AffectedOrders;
import com.ome.store.OrderStore;
import com.ome.store.OrderView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Writes order and trade history to the database <b>off the engine thread</b>.
 *
 * <p>On the engine thread it only enqueues immutable changes (latest {@link OrderView}s and
 * {@link Trade}s). A single background thread drains the queue in batches and writes each
 * batch in one transaction. If the database is down, the batch is retried with backoff; the
 * queue fills up and the engine then blocks (backpressure) rather than dropping history.
 *
 * <p>Losing queued changes in a crash is fine: the journal is the source of truth, and
 * recovery replays it through this writer, whose upserts are idempotent.
 *
 * <p>Must be registered after {@link OrderStore} so it reads the updated views.
 */
public class ProjectionWriter implements EngineListener {

    private static final Logger log = LoggerFactory.getLogger(ProjectionWriter.class);

    private sealed interface Change permits OrderChange, TradeChange {
    }

    private record OrderChange(OrderView view) implements Change {
    }

    private record TradeChange(Trade trade) implements Change {
    }

    private final OrderStore orderStore;
    private final OrderRepository orders;
    private final TradeRepository trades;
    private final TransactionTemplate tx;
    private final int batchSize;
    private final BlockingQueue<Change> queue;
    private final AtomicLong enqueued = new AtomicLong();
    private final AtomicLong written = new AtomicLong();
    private final Thread worker;
    private volatile boolean running = true;

    public ProjectionWriter(OrderStore orderStore, OrderRepository orders, TradeRepository trades,
                            TransactionTemplate tx, int queueCapacity, int batchSize) {
        this.orderStore = orderStore;
        this.orders = orders;
        this.trades = trades;
        this.tx = tx;
        this.batchSize = batchSize;
        this.queue = new LinkedBlockingQueue<>(queueCapacity);
        this.worker = new Thread(this::run, "ome-projection-writer");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    @Override
    public void onProcessed(OrderCommand command, MatchResult result) {
        for (Trade t : result.trades()) {
            enqueue(new TradeChange(t));
        }
        for (long orderId : AffectedOrders.of(result)) {
            orderStore.find(orderId).ifPresent(v -> enqueue(new OrderChange(v)));
        }
    }

    private void enqueue(Change change) {
        try {
            queue.put(change); // blocks only if the database has fallen far behind
            enqueued.incrementAndGet();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while queueing projection change", e);
        }
    }

    private void run() {
        List<Change> batch = new ArrayList<>(batchSize);
        while (running || !queue.isEmpty()) {
            try {
                Change first = queue.poll(100, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                batch.add(first);
                queue.drainTo(batch, batchSize - 1);
                writeWithRetry(batch);
                written.addAndGet(batch.size());
                batch.clear();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void writeWithRetry(List<Change> batch) throws InterruptedException {
        // Keep only the latest view per order: an order touched 3 times in a batch is written once.
        Map<Long, OrderView> latestOrders = new LinkedHashMap<>();
        List<Trade> newTrades = new ArrayList<>();
        for (Change c : batch) {
            switch (c) {
                case OrderChange oc -> latestOrders.put(oc.view().orderId(), oc.view());
                case TradeChange tc -> newTrades.add(tc.trade());
            }
        }
        long backoffMs = 100;
        while (true) {
            try {
                tx.executeWithoutResult(status -> {
                    trades.insertMissing(newTrades);
                    orders.upsertAll(latestOrders.values());
                });
                return;
            } catch (RuntimeException e) {
                if (!running && Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException();
                }
                log.error("Projection write of {} changes failed; retrying in {} ms", batch.size(), backoffMs, e);
                Thread.sleep(backoffMs);
                backoffMs = Math.min(backoffMs * 2, 5_000);
            }
        }
    }

    /**
     * Waits until everything enqueued so far has been written.
     *
     * @return {@code true} if caught up within the timeout
     */
    public boolean flush(Duration timeout) {
        long target = enqueued.get();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (written.get() < target) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    /** Writes everything queued, then stops the worker. Call after the sequencers have drained. */
    public boolean close(Duration timeout) {
        boolean flushed = flush(timeout);
        running = false;
        try {
            worker.join(timeout.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return flushed;
    }

    /** Changes waiting to be written (for metrics). */
    public long lag() {
        return enqueued.get() - written.get();
    }
}
