package com.ome.recovery;

import com.ome.engine.util.IdGenerator;
import com.ome.persistence.JdbcCommandJournal;
import com.ome.persistence.ProjectionWriter;
import com.ome.persistence.SnapshotRepository;
import com.ome.persistence.TradeRepository;
import com.ome.sequencer.EngineListener;
import com.ome.sequencer.SequencedCommand;
import com.ome.sequencer.SequencerManager;
import com.ome.sequencer.SymbolSequencer;
import com.ome.store.OrderStore;
import com.ome.store.TradeStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Rebuilds all in-memory state at startup, before any request is accepted:
 * <ol>
 *   <li>Per symbol: load the latest snapshot (if any) into the engine and the order store.</li>
 *   <li>Replay journaled commands after the snapshot, through the order store and the
 *       projection writer (which repairs any rows lost in a crash). WebSocket publishers are
 *       not notified, so clients don't receive replayed messages.</li>
 *   <li>Wait for the projection to catch up, then preload recent trades from the database.</li>
 *   <li>Advance the order id generator past every journaled order id.</li>
 * </ol>
 */
public class RecoveryService {

    private static final Logger log = LoggerFactory.getLogger(RecoveryService.class);
    private static final int REPLAY_BATCH = 5_000;

    private final SequencerManager sequencers;
    private final JdbcCommandJournal journal;
    private final SnapshotRepository snapshots;
    private final TradeRepository trades;
    private final OrderStore orderStore;
    private final TradeStore tradeStore;
    private final ProjectionWriter projection;
    private final IdGenerator orderIds;
    private volatile List<Result> lastResults = List.of();

    public RecoveryService(SequencerManager sequencers, JdbcCommandJournal journal, SnapshotRepository snapshots,
                           TradeRepository trades, OrderStore orderStore, TradeStore tradeStore,
                           ProjectionWriter projection, IdGenerator orderIds) {
        this.sequencers = sequencers;
        this.journal = journal;
        this.snapshots = snapshots;
        this.trades = trades;
        this.orderStore = orderStore;
        this.tradeStore = tradeStore;
        this.projection = projection;
        this.orderIds = orderIds;
    }

    public record Result(String symbol, long snapshotSequence, long replayed, long finalSequence) {
    }

    public List<Result> recover() {
        long started = System.currentTimeMillis();
        List<Result> results = sequencers.symbols().stream().map(this::recover).toList();

        if (!projection.flush(Duration.ofMinutes(5))) {
            throw new IllegalStateException("Projection did not catch up after replay");
        }
        for (String symbol : sequencers.symbols()) {
            tradeStore.preload(symbol, trades.recent(symbol, tradeStore.capacityPerSymbol()));
        }
        orderIds.advanceTo(journal.maxOrderId());

        log.info("Recovery finished in {} ms: {} (next order id > {})",
                System.currentTimeMillis() - started, results, orderIds.current());
        lastResults = results;
        return results;
    }

    /** What the last {@link #recover()} did, per symbol (for diagnostics and tests). */
    public List<Result> lastResults() {
        return lastResults;
    }

    private Result recover(String symbol) {
        SymbolSequencer sequencer = sequencers.sequencer(symbol);
        long from = 0;

        Optional<EngineSnapshot> snapshot = snapshots.latest(symbol);
        if (snapshot.isPresent()) {
            EngineSnapshot s = snapshot.get();
            orderStore.restore(s.restingOrders());
            sequencer.restore(s.sequence(), s.toEngineOrders(), s.lastTradeId(), s.lastTradePrice()).join();
            from = s.sequence();
        }

        List<EngineListener> replayListeners = List.of(orderStore, projection);
        long replayed = 0;
        long last = from;
        while (true) {
            List<SequencedCommand> batch = journal.readAfter(symbol, last, REPLAY_BATCH);
            if (batch.isEmpty()) {
                break;
            }
            last = sequencer.replay(batch, replayListeners).join();
            replayed += batch.size();
        }
        return new Result(symbol, from, replayed, last);
    }
}
