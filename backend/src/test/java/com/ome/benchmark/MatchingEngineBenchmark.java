package com.ome.benchmark;

import com.ome.engine.MatchResult;
import com.ome.engine.MatchingEngine;
import com.ome.engine.model.Order;
import com.ome.engine.model.Side;
import com.ome.engine.util.IdGenerator;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * The matching core alone: no threads, no I/O. This is the upper bound for one symbol.
 *
 * <p>Each benchmark keeps the book at a constant size (every operation is balanced), so the
 * numbers don't drift as the book grows during a run.
 */
@State(Scope.Thread)
@BenchmarkMode({Mode.Throughput, Mode.SampleTime})
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 1, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
public class MatchingEngineBenchmark {

    static final String SYMBOL = "BTC-USD";
    static final long MID = 5_000_000;     // $50,000.00 in ticks
    static final int LEVELS = 100;         // resting depth per side
    static final int ORDERS_PER_LEVEL = 10;
    static final int FLOW_SIZE = 1 << 16;  // pre-generated mixed flow, replayed cyclically
    static final int CANCEL_WINDOW = 2_000; // max flow orders left resting

    MatchingEngine engine;
    long nextId;
    Random rnd;

    // Pre-generated mixed flow (primitive arrays: generating it isn't part of the measurement).
    boolean[] flowBuy;
    long[] flowPrice;
    long[] flowQty;
    int flowIndex;
    long firstFlowId;

    @Setup(Level.Iteration)
    public void setUp() {
        engine = new MatchingEngine(SYMBOL, new IdGenerator(), () -> 0L);
        nextId = 1;
        rnd = new Random(42);
        // A realistic resting book: 100 levels per side around the mid, 10 orders each.
        for (int level = 1; level <= LEVELS; level++) {
            for (int i = 0; i < ORDERS_PER_LEVEL; i++) {
                engine.process(Order.limit(nextId++, "mm", SYMBOL, Side.BUY, MID - level, 100, 0));
                engine.process(Order.limit(nextId++, "mm", SYMBOL, Side.SELL, MID + level, 100, 0));
            }
        }
        flowBuy = new boolean[FLOW_SIZE];
        flowPrice = new long[FLOW_SIZE];
        flowQty = new long[FLOW_SIZE];
        for (int i = 0; i < FLOW_SIZE; i++) {
            flowBuy[i] = rnd.nextBoolean();
            // Mostly passive, sometimes crossing by a few ticks: buys at MID-20..MID+5, sells mirrored.
            int offset = rnd.nextInt(26) - 20;
            flowPrice[i] = flowBuy[i] ? MID + offset : MID - offset;
            flowQty[i] = 50 + rnd.nextInt(100);
        }
        flowIndex = 0;
        firstFlowId = nextId;
    }

    /** Add a passive order deep in the book, then cancel it: the bread and butter of market makers. */
    @Benchmark
    public void placeAndCancel(Blackhole bh) {
        long id = nextId++;
        bh.consume(engine.process(Order.limit(id, "mm", SYMBOL, Side.BUY, MID - 1 - rnd.nextInt(LEVELS), 100, 0)));
        bh.consume(engine.cancel(id));
    }

    /** A taker order that fully fills one resting order, then the maker replenishes it. */
    @Benchmark
    public void aggressiveMatchAndReplenish(Blackhole bh) {
        bh.consume(engine.process(Order.limit(nextId++, "taker", SYMBOL, Side.BUY, MID + 1, 100, 0)));
        bh.consume(engine.process(Order.limit(nextId++, "mm", SYMBOL, Side.SELL, MID + 1, 100, 0)));
    }

    /** A taker sweeping 5 price levels (50 orders), then those levels are rebuilt. */
    @Benchmark
    @OutputTimeUnit(TimeUnit.MILLISECONDS)
    public void sweepFiveLevels(Blackhole bh) {
        bh.consume(engine.process(Order.limit(nextId++, "taker", SYMBOL, Side.BUY, MID + 5, 5 * ORDERS_PER_LEVEL * 100, 0)));
        for (int level = 1; level <= 5; level++) {
            for (int i = 0; i < ORDERS_PER_LEVEL; i++) {
                engine.process(Order.limit(nextId++, "mm", SYMBOL, Side.SELL, MID + level, 100, 0));
            }
        }
    }

    /**
     * A mixed stream: passive and crossing orders on both sides. Each op places one order and
     * cancels the flow order placed {@link #CANCEL_WINDOW} ops earlier (often already filled, then
     * the cancel is a cheap rejection). This bounds the flow's resting orders to the window, so
     * the book reaches a steady state instead of growing for the whole run.
     */
    @Benchmark
    public MatchResult mixedFlow() {
        int i = flowIndex++ & (FLOW_SIZE - 1);
        long id = nextId++;
        MatchResult r = engine.process(Order.limit(id, "flow", SYMBOL, flowBuy[i] ? Side.BUY : Side.SELL,
                flowPrice[i], flowQty[i], 0));
        if (id - CANCEL_WINDOW >= firstFlowId) {
            engine.cancel(id - CANCEL_WINDOW);
        }
        return r;
    }
}
