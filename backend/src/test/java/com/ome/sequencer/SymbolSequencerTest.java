package com.ome.sequencer;

import com.ome.engine.MatchResult;
import com.ome.engine.MatchingEngine;
import com.ome.engine.book.LevelView;
import com.ome.engine.book.OrderBookSnapshot;
import com.ome.engine.event.CancelRejectedEvent;
import com.ome.engine.event.OrderCancelledEvent;
import com.ome.engine.model.Order;
import com.ome.engine.model.Side;
import com.ome.engine.model.Trade;
import com.ome.engine.util.IdGenerator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(30)
class SymbolSequencerTest {

    private static final String SYMBOL = "BTC-USD";

    private final AtomicLong ids = new AtomicLong();
    private SymbolSequencer sequencer;

    @AfterEach
    void tearDown() {
        if (sequencer != null) {
            sequencer.shutdown(Duration.ofSeconds(5));
        }
    }

    private SymbolSequencer newSequencer(int capacity) {
        return new SymbolSequencer(new MatchingEngine(SYMBOL, new IdGenerator(), () -> 0L), capacity);
    }

    private Order limit(Side side, long price, long qty) {
        return Order.limit(ids.incrementAndGet(), "acc", SYMBOL, side, price, qty, 0L);
    }

    private OrderCommand place(Order o) {
        return new OrderCommand.Place(o);
    }

    @Test
    void processesPlaceAndCancelAndReturnsResults() {
        sequencer = newSequencer(100);
        Order resting = limit(Side.SELL, 100, 5);

        sequencer.submit(place(resting)).join();
        MatchResult trade = sequencer.submit(place(limit(Side.BUY, 100, 2))).join();
        MatchResult cancel = sequencer.submit(new OrderCommand.Cancel(SYMBOL, resting.orderId())).join();
        MatchResult cancelAgain = sequencer.submit(new OrderCommand.Cancel(SYMBOL, resting.orderId())).join();

        assertThat(trade.trades()).singleElement().extracting(Trade::quantity).isEqualTo(2L);
        assertThat(cancel.eventsOf(OrderCancelledEvent.class)).singleElement()
                .extracting(OrderCancelledEvent::cancelledQuantity).isEqualTo(3L);
        assertThat(cancelAgain.events()).singleElement().isInstanceOf(CancelRejectedEvent.class);
        assertThat(sequencer.processedCount()).isEqualTo(4);
    }

    @Test
    void commandsAreAppliedInSubmissionOrder() {
        sequencer = newSequencer(10_000);
        List<Long> seenByListener = new CopyOnWriteArrayList<>();
        sequencer.addListener((cmd, result) -> seenByListener.add(((OrderCommand.Place) cmd).order().orderId()));

        // Three makers at the same price, submitted back-to-back without waiting.
        Order first = limit(Side.SELL, 100, 1);
        Order second = limit(Side.SELL, 100, 1);
        Order third = limit(Side.SELL, 100, 1);
        sequencer.submit(place(first));
        sequencer.submit(place(second));
        sequencer.submit(place(third));
        MatchResult r = sequencer.submit(place(limit(Side.BUY, 100, 3))).join();

        // Time priority must reflect submission order.
        assertThat(r.trades()).extracting(Trade::makerOrderId)
                .containsExactly(first.orderId(), second.orderId(), third.orderId());
        assertThat(seenByListener).containsExactly(1L, 2L, 3L, 4L);
    }

    @Test
    void engineIsOnlyEverTouchedByOneThread() throws Exception {
        sequencer = newSequencer(100_000);
        Set<String> listenerThreads = ConcurrentHashMap.newKeySet();
        Set<Boolean> onEngineThread = ConcurrentHashMap.newKeySet();
        sequencer.addListener((cmd, result) -> {
            listenerThreads.add(Thread.currentThread().getName());
            onEngineThread.add(sequencer.isEngineThread());
        });

        runConcurrently(8, 500, (t, i) -> sequencer.submit(place(randomish(t, i))));
        sequencer.snapshot(1).join(); // barrier: everything before it has been processed

        assertThat(listenerThreads).containsExactly("ome-engine-" + SYMBOL);
        assertThat(onEngineThread).containsExactly(true);
        assertThat(sequencer.isEngineThread()).isFalse(); // test thread
    }

    @Test
    void concurrentSubmittersProduceAConsistentBook() throws Exception {
        sequencer = newSequencer(100_000);
        List<CompletableFuture<MatchResult>> futures = new CopyOnWriteArrayList<>();
        AtomicLong tradedQty = new AtomicLong();
        sequencer.addListener((cmd, result) ->
                result.trades().forEach(t -> tradedQty.addAndGet(t.quantity())));

        int threads = 8;
        int perThread = 1_000;
        runConcurrently(threads, perThread, (t, i) -> futures.add(sequencer.submit(place(randomish(t, i)))));

        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        assertThat(futures).hasSize(threads * perThread);
        assertThat(sequencer.processedCount()).isEqualTo(threads * perThread);

        OrderBookSnapshot snap = sequencer.snapshot(Integer.MAX_VALUE).join();
        long restingQty = snap.bids().stream().mapToLong(LevelView::quantity).sum()
                + snap.asks().stream().mapToLong(LevelView::quantity).sum();
        long submittedQty = futures.size() * 2L; // every order has qty 2
        // Every lot either traded (counted on both sides) or rests on the book.
        assertThat(restingQty + 2 * tradedQty.get()).isEqualTo(submittedQty);

        if (!snap.bids().isEmpty() && !snap.asks().isEmpty()) {
            assertThat(snap.bids().get(0).price()).isLessThan(snap.asks().get(0).price());
        }
    }

    @Test
    void queriesSeeAllPreviouslySubmittedCommands() {
        sequencer = newSequencer(1_000);
        for (int i = 0; i < 100; i++) {
            sequencer.submit(place(limit(Side.BUY, 100, 1)));
        }
        // No join on the submits: the query is queued behind them, so it must see all 100.
        OrderBookSnapshot snap = sequencer.snapshot(5).join();

        assertThat(snap.bids()).containsExactly(new LevelView(100, 100, 100));
    }

    @Test
    void fullQueueRejectsWithQueueFull() throws Exception {
        sequencer = newSequencer(2);
        CountDownLatch blockEngine = new CountDownLatch(1);
        CountDownLatch engineBlocked = new CountDownLatch(1);
        sequencer.addListener((cmd, result) -> {
            engineBlocked.countDown();
            await(blockEngine);
        });

        CompletableFuture<MatchResult> running = sequencer.submit(place(limit(Side.BUY, 90, 1)));
        assertThat(engineBlocked.await(5, TimeUnit.SECONDS)).isTrue(); // engine thread is busy

        CompletableFuture<MatchResult> queued1 = sequencer.submit(place(limit(Side.BUY, 91, 1)));
        CompletableFuture<MatchResult> queued2 = sequencer.submit(place(limit(Side.BUY, 92, 1)));
        CompletableFuture<MatchResult> rejected = sequencer.submit(place(limit(Side.BUY, 93, 1)));

        assertRejected(rejected, SequencerRejectedException.Reason.QUEUE_FULL);
        assertThat(sequencer.queueSize()).isEqualTo(2);

        blockEngine.countDown();
        CompletableFuture.allOf(running, queued1, queued2).join();
        assertThat(sequencer.snapshot(10).join().bids()).extracting(LevelView::price)
                .containsExactly(92L, 91L, 90L); // the rejected order never reached the book
    }

    @Test
    void engineExceptionFailsOnlyThatCommand() {
        sequencer = newSequencer(100);
        Order resting = limit(Side.BUY, 100, 1);
        sequencer.submit(place(resting)).join();

        // Re-submitting an instance the engine already owns makes the engine throw.
        CompletableFuture<MatchResult> bad = sequencer.submit(place(resting));
        MatchResult next = sequencer.submit(place(limit(Side.SELL, 100, 1))).join();

        assertThatThrownBy(bad::get).isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);
        assertThat(next.trades()).hasSize(1); // thread still alive and book intact
    }

    @Test
    void listenerExceptionDoesNotBreakTheEngine() {
        sequencer = newSequencer(100);
        List<Long> healthyListenerSaw = new ArrayList<>();
        sequencer.addListener((cmd, result) -> {
            throw new IllegalStateException("boom");
        });
        sequencer.addListener((cmd, result) -> healthyListenerSaw.add(sequencer.processedCount()));

        MatchResult r1 = sequencer.submit(place(limit(Side.SELL, 100, 1))).join();
        MatchResult r2 = sequencer.submit(place(limit(Side.BUY, 100, 1))).join();

        assertThat(r1.events()).isNotEmpty();
        assertThat(r2.trades()).hasSize(1);
        assertThat(healthyListenerSaw).containsExactly(1L, 2L);
    }

    @Test
    void listenersRunBeforeTheCallerSeesTheResult() {
        sequencer = newSequencer(100);
        List<MatchResult> journal = new CopyOnWriteArrayList<>();
        sequencer.addListener((cmd, result) -> journal.add(result));

        MatchResult r = sequencer.submit(place(limit(Side.BUY, 100, 1))).join();

        assertThat(journal).containsExactly(r);
    }

    @Test
    void rejectsCommandForAnotherSymbol() {
        sequencer = newSequencer(100);
        Order eth = Order.limit(1, "acc", "ETH-USD", Side.BUY, 100, 1, 0L);

        CompletableFuture<MatchResult> f = sequencer.submit(place(eth));

        assertThatThrownBy(f::join).hasCauseInstanceOf(IllegalArgumentException.class);
        assertThat(sequencer.processedCount()).isZero();
    }

    @Test
    void shutdownDrainsQueuedCommandsThenRejectsNewOnes() throws Exception {
        sequencer = newSequencer(10_000);
        CountDownLatch blockEngine = new CountDownLatch(1);
        sequencer.addListener((cmd, result) -> await(blockEngine));

        List<CompletableFuture<MatchResult>> pending = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            pending.add(sequencer.submit(place(limit(Side.BUY, 100, 1))));
        }

        CompletableFuture<Boolean> drained = CompletableFuture.supplyAsync(() -> sequencer.shutdown(Duration.ofSeconds(10)));
        waitUntil(sequencer::isShutdown);

        assertRejected(sequencer.submit(place(limit(Side.BUY, 100, 1))), SequencerRejectedException.Reason.SHUT_DOWN);

        blockEngine.countDown();
        assertThat(drained.get(10, TimeUnit.SECONDS)).isTrue();
        assertThat(pending).allMatch(f -> f.isDone() && !f.isCompletedExceptionally());
        assertThat(sequencer.processedCount()).isEqualTo(50);
    }

    @Test
    void invalidCapacityIsRejected() {
        assertThatThrownBy(() -> newSequencer(0)).isInstanceOf(IllegalArgumentException.class);
    }

    // ---------------------------------------------------------------- helpers

    /** Deterministic mix of crossing buys and sells around 100, qty 2. */
    private Order randomish(int thread, int i) {
        Side side = (thread + i) % 2 == 0 ? Side.BUY : Side.SELL;
        long price = 98 + ((thread * 31L + i * 7L) % 5); // 98..102
        return limit(side, price, 2);
    }

    @FunctionalInterface
    private interface Work {
        void run(int thread, int index);
    }

    private static void runConcurrently(int threads, int perThread, Work work) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<Void>> done = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int thread = t;
            done.add(CompletableFuture.runAsync(() -> {
                await(start);
                for (int i = 0; i < perThread; i++) {
                    work.run(thread, i);
                }
            }, pool));
        }
        start.countDown();
        CompletableFuture.allOf(done.toArray(CompletableFuture[]::new)).get(20, TimeUnit.SECONDS);
        pool.shutdown();
    }

    private static void assertRejected(CompletableFuture<?> f, SequencerRejectedException.Reason reason) {
        assertThat(f).isCompletedExceptionally();
        assertThatThrownBy(f::join).cause()
                .isInstanceOf(SequencerRejectedException.class)
                .extracting(e -> ((SequencerRejectedException) e).reason())
                .isEqualTo(reason);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met in time");
            }
            Thread.sleep(5);
        }
    }
}
