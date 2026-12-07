package com.ome.sequencer;

import com.ome.engine.MatchResult;
import com.ome.engine.MatchingEngine;
import com.ome.engine.event.EngineEvent;
import com.ome.engine.model.Order;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;
import com.ome.engine.util.IdGenerator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(30)
class SequencerJournalReplayTest {

    private static final String BTC = "BTC-USD";

    private final List<SymbolSequencer> created = new ArrayList<>();

    @AfterEach
    void tearDown() {
        created.forEach(s -> s.shutdown(Duration.ofSeconds(5)));
    }

    private SymbolSequencer sequencer(CommandJournal journal, long... clockValues) {
        AtomicLong tick = new AtomicLong();
        SymbolSequencer s = new SymbolSequencer(new MatchingEngine(BTC, new IdGenerator(), () -> -1L), 10_000, journal,
                () -> clockValues.length == 0 ? 1_000 + tick.incrementAndGet() : clockValues[(int) tick.getAndIncrement()]);
        created.add(s);
        return s;
    }

    private static Order limit(long id, Side side, long price, long qty) {
        return Order.limit(id, "acc", BTC, side, price, qty, 0L);
    }

    // ---------------------------------------------------------------- write-ahead journal

    @Test
    void commandsAreJournaledWithGapFreeSequenceBeforeListenersRun() {
        List<String> trace = new CopyOnWriteArrayList<>();
        List<SequencedCommand> journal = new CopyOnWriteArrayList<>();
        SymbolSequencer s = sequencer(c -> {
            journal.add(c);
            trace.add("journal " + c.sequence());
        }, 500L, 600L, 700L);
        s.addListener((cmd, result) -> trace.add("listener"));

        s.submit(new OrderCommand.Place(limit(1, Side.SELL, 100, 1))).join();
        s.submit(new OrderCommand.Place(limit(2, Side.BUY, 100, 1))).join();
        s.submit(new OrderCommand.Cancel(BTC, 99)).join();

        assertThat(journal).extracting(SequencedCommand::sequence).containsExactly(1L, 2L, 3L);
        assertThat(journal).extracting(SequencedCommand::timestamp).containsExactly(500L, 600L, 700L);
        assertThat(trace).containsExactly("journal 1", "listener", "journal 2", "listener", "journal 3", "listener");
        assertThat(s.processedCount()).isEqualTo(3);
    }

    @Test
    void engineEventsUseTheJournaledTimestampNotTheEngineClock() {
        SymbolSequencer s = sequencer(CommandJournal.NONE, 12_345L);

        MatchResult r = s.submit(new OrderCommand.Place(limit(1, Side.BUY, 100, 1))).join();

        assertThat(r.events()).extracting(EngineEvent::timestamp).containsOnly(12_345L);
    }

    @Test
    void journalFailureRejectsTheCommandAndLeavesTheEngineUntouched() {
        AtomicBoolean fail = new AtomicBoolean(true);
        List<SequencedCommand> journal = new CopyOnWriteArrayList<>();
        SymbolSequencer s = sequencer(c -> {
            if (fail.get()) {
                throw new IllegalStateException("disk full");
            }
            journal.add(c);
        });
        List<OrderCommand> listenerSaw = new CopyOnWriteArrayList<>();
        s.addListener((cmd, result) -> listenerSaw.add(cmd));

        var failed = s.submit(new OrderCommand.Place(limit(1, Side.BUY, 100, 5)));

        assertThatThrownBy(failed::join).hasRootCauseMessage("disk full");
        assertThat(s.processedCount()).isZero();
        assertThat(listenerSaw).isEmpty();
        assertThat(s.snapshot(5).join().bids()).isEmpty();

        fail.set(false);
        s.submit(new OrderCommand.Place(limit(2, Side.BUY, 100, 5))).join();
        assertThat(journal).singleElement().extracting(SequencedCommand::sequence).isEqualTo(1L); // seq reused, no gap
    }

    // ---------------------------------------------------------------- replay & restore

    @Test
    void replayAppliesCommandsWithoutJournalingAndOnlyNotifiesReplayListeners() {
        List<SequencedCommand> journal = new CopyOnWriteArrayList<>();
        SymbolSequencer s = sequencer(journal::add);
        List<OrderCommand> live = new CopyOnWriteArrayList<>();
        List<OrderCommand> replayed = new CopyOnWriteArrayList<>();
        s.addListener((cmd, r) -> live.add(cmd));

        long last = s.replay(List.of(
                new SequencedCommand(1, 10, new OrderCommand.Place(limit(1, Side.SELL, 100, 2))),
                new SequencedCommand(2, 20, new OrderCommand.Place(limit(2, Side.BUY, 100, 1)))
        ), List.of((cmd, r) -> replayed.add(cmd))).join();

        assertThat(last).isEqualTo(2);
        assertThat(s.processedCount()).isEqualTo(2);
        assertThat(journal).isEmpty();
        assertThat(live).isEmpty();
        assertThat(replayed).hasSize(2);
        assertThat(s.snapshot(5).join().asks()).singleElement().satisfies(l -> assertThat(l.quantity()).isEqualTo(1));

        // live commands continue the sequence
        s.submit(new OrderCommand.Cancel(BTC, 1)).join();
        assertThat(journal).singleElement().extracting(SequencedCommand::sequence).isEqualTo(3L);
    }

    @Test
    void replayDetectsGapsInTheJournal() {
        SymbolSequencer s = sequencer(CommandJournal.NONE);

        var f = s.replay(List.of(
                new SequencedCommand(1, 1, new OrderCommand.Cancel(BTC, 1)),
                new SequencedCommand(3, 1, new OrderCommand.Cancel(BTC, 2))), List.of());

        assertThatThrownBy(f::join).hasRootCauseInstanceOf(IllegalStateException.class)
                .hasMessageContaining("expected seq 2 but got 3");
    }

    @Test
    void restoreSetsStateAndSequenceThenReplayContinues() {
        SymbolSequencer s = sequencer(CommandJournal.NONE);
        Order resting = Order.restore(7, "acc", BTC, Side.SELL, OrderType.LIMIT, TimeInForce.GTC, 100, 10, 4, 0L);

        s.restore(50, List.of(resting), 12, 99L).join();
        assertThat(s.processedCount()).isEqualTo(50);
        assertThat(s.query(MatchingEngine::lastTradePrice).join()).isEqualTo(99L);

        s.replay(List.of(new SequencedCommand(51, 1, new OrderCommand.Place(limit(8, Side.BUY, 100, 4)))), List.of()).join();

        assertThat(s.processedCount()).isEqualTo(51);
        assertThat(s.query(MatchingEngine::lastTradeId).join()).isEqualTo(13); // continues after the restored counter
        assertThat(s.snapshot(5).join().asks()).isEmpty();                     // restored 4 lots fully taken
    }

    @Test
    void restoreIsRefusedOnceCommandsWereProcessed() {
        SymbolSequencer s = sequencer(CommandJournal.NONE);
        s.submit(new OrderCommand.Cancel(BTC, 1)).join();

        assertThatThrownBy(() -> s.restore(5, List.of(), 0, null).join())
                .hasRootCauseInstanceOf(IllegalStateException.class);
    }

    // ---------------------------------------------------------------- determinism

    /** The core recovery guarantee: replaying the journal reproduces every event exactly. */
    @Test
    void replayingTheJournalReproducesIdenticalEventsAndBook() {
        List<SequencedCommand> journal = new CopyOnWriteArrayList<>();
        SymbolSequencer original = sequencer(journal::add);
        List<MatchResult> originalResults = new ArrayList<>();
        Random rnd = new Random(2026);
        List<Long> ids = new ArrayList<>();
        for (long id = 1; id <= 3_000; id++) {
            OrderCommand cmd;
            if (!ids.isEmpty() && rnd.nextInt(5) == 0) {
                cmd = new OrderCommand.Cancel(BTC, ids.remove(rnd.nextInt(ids.size())));
            } else {
                Side side = rnd.nextBoolean() ? Side.BUY : Side.SELL;
                cmd = new OrderCommand.Place(rnd.nextInt(10) == 0
                        ? Order.market(id, "a" + rnd.nextInt(3), BTC, side, 1 + rnd.nextInt(5), 0L)
                        : Order.limit(id, "a" + rnd.nextInt(3), BTC, side, 95 + rnd.nextInt(11), 1 + rnd.nextInt(5), 0L));
                ids.add(id);
            }
            originalResults.add(original.submit(cmd).join());
        }

        // Fresh engine fed only from the journal (with fresh Order objects, as the DB would give).
        List<SequencedCommand> fromDb = journal.stream().map(SequencerJournalReplayTest::copy).toList();
        SymbolSequencer recovered = sequencer(CommandJournal.NONE);
        List<MatchResult> replayedResults = new CopyOnWriteArrayList<>();
        recovered.replay(fromDb, List.of((cmd, r) -> replayedResults.add(r))).join();

        assertThat(replayedResults).isEqualTo(originalResults);
        assertThat(recovered.snapshot(1_000).join()).isEqualTo(original.snapshot(1_000).join());
        assertThat(recovered.query(MatchingEngine::lastTradeId).join())
                .isEqualTo(original.query(MatchingEngine::lastTradeId).join());
        assertThat(recovered.processedCount()).isEqualTo(original.processedCount());
    }

    private static SequencedCommand copy(SequencedCommand c) {
        OrderCommand cmd = switch (c.command()) {
            case OrderCommand.Place p -> {
                Order o = p.order();
                yield new OrderCommand.Place(o.isMarket()
                        ? Order.market(o.orderId(), o.accountId(), o.symbol(), o.side(), o.quantity(), o.timeInForce(), o.timestamp())
                        : Order.limit(o.orderId(), o.accountId(), o.symbol(), o.side(), o.price(), o.quantity(), o.timeInForce(), o.timestamp()));
            }
            case OrderCommand.Cancel x -> x;
        };
        return new SequencedCommand(c.sequence(), c.timestamp(), cmd);
    }
}
