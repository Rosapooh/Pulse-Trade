package com.ome.benchmark;

import com.ome.engine.MatchResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openjdk.jmh.infra.Blackhole;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs each benchmark body directly (no JMH) and checks it measures what it claims: the book
 * stays the same size, matching really happens, journals really write. A benchmark that silently
 * does nothing would report impressive, meaningless numbers.
 */
class BenchmarkSmokeTest {

    private static final Blackhole BH = new Blackhole(
            "Today's password is swordfish. I understand instantiating Blackholes directly is dangerous.");

    private static MatchingEngineBenchmark engineBench() {
        MatchingEngineBenchmark b = new MatchingEngineBenchmark();
        b.setUp();
        return b;
    }

    private static int bookSize(MatchingEngineBenchmark b) {
        return b.engine.book().orderCount();
    }

    @Test
    void placeAndCancelKeepsTheBookConstant() {
        MatchingEngineBenchmark b = engineBench();
        int before = bookSize(b);
        for (int i = 0; i < 10_000; i++) {
            b.placeAndCancel(BH);
        }
        assertThat(bookSize(b)).isEqualTo(before).isEqualTo(2 * MatchingEngineBenchmark.LEVELS * MatchingEngineBenchmark.ORDERS_PER_LEVEL);
    }

    @Test
    void aggressiveMatchReallyTradesAndKeepsTheBookConstant() {
        MatchingEngineBenchmark b = engineBench();
        int before = bookSize(b);
        long tradesBefore = b.engine.lastTradeId();
        for (int i = 0; i < 10_000; i++) {
            b.aggressiveMatchAndReplenish(BH);
        }
        assertThat(b.engine.lastTradeId() - tradesBefore).isEqualTo(10_000);
        assertThat(bookSize(b)).isEqualTo(before);
    }

    @Test
    void sweepReallyTakesFiftyOrdersAndRebuilds() {
        MatchingEngineBenchmark b = engineBench();
        int before = bookSize(b);
        b.sweepFiveLevels(BH);
        assertThat(b.engine.lastTradeId()).isEqualTo(50);
        assertThat(bookSize(b)).isEqualTo(before);
    }

    @Test
    void mixedFlowTradesAndStaysBounded() {
        MatchingEngineBenchmark b = engineBench();
        long trades = 0;
        for (int i = 0; i < 200_000; i++) {
            MatchResult r = b.mixedFlow();
            trades += r.trades().size();
        }
        assertThat(trades).as("the flow must cross often enough to exercise matching").isGreaterThan(20_000);
        assertThat(bookSize(b)).as("the cancel window keeps the book at a steady size")
                .isLessThanOrEqualTo(2 * MatchingEngineBenchmark.LEVELS * MatchingEngineBenchmark.ORDERS_PER_LEVEL
                        + MatchingEngineBenchmark.CANCEL_WINDOW);
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "h2-memory", "h2-file"})
    void sequencerRoundTripWorksWithEveryJournal(String journal) throws Exception {
        SequencerBenchmark b = new SequencerBenchmark();
        b.journal = journal;
        b.setUp();
        try {
            for (int i = 0; i < 200; i++) {
                assertThat(b.placeAndCancelRoundTrip().events()).isNotEmpty();
            }
            assertThat(b.sequencer.processedCount()).isEqualTo(400);
        } finally {
            b.tearDown();
        }
    }
}
