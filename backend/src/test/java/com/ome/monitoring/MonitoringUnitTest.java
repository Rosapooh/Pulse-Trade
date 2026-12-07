package com.ome.monitoring;

import com.ome.engine.EngineRegistry;
import com.ome.engine.MatchingEngine;
import com.ome.engine.model.Order;
import com.ome.engine.model.Side;
import com.ome.engine.util.IdGenerator;
import com.ome.persistence.ProjectionWriter;
import com.ome.sequencer.OrderCommand;
import com.ome.sequencer.SequencerManager;
import com.ome.sequencer.SymbolSequencer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MonitoringUnitTest {

    private static final String BTC = "BTC-USD";
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final List<SymbolSequencer> sequencers = new ArrayList<>();
    private final List<SequencerManager> managers = new ArrayList<>();

    @AfterEach
    void tearDown() {
        sequencers.forEach(s -> s.shutdown(Duration.ofSeconds(5)));
        managers.forEach(m -> m.shutdown(Duration.ofSeconds(5)));
    }

    private static Order limit(long id, Side side) {
        return Order.limit(id, "acc", BTC, side, 100, 1, 0);
    }

    @Test
    void sequencerRecordsStageTimingsPerSymbolAndCommandType() {
        SymbolSequencer s = new SymbolSequencer(new MatchingEngine(BTC), 100);
        sequencers.add(s);
        s.setMetrics(new MicrometerSequencerMetrics(registry, List.of(BTC)));

        s.submit(new OrderCommand.Place(limit(1, Side.SELL))).join();
        s.submit(new OrderCommand.Place(limit(2, Side.BUY))).join();
        s.submit(new OrderCommand.Cancel(BTC, 99)).join();

        for (String stage : List.of("ome.sequencer.journal", "ome.engine.match", "ome.sequencer.listeners")) {
            assertThat(registry.get(stage).tags("symbol", BTC, "command", "place").timer().count()).as(stage).isEqualTo(2);
            assertThat(registry.get(stage).tags("symbol", BTC, "command", "cancel").timer().count()).as(stage).isEqualTo(1);
        }
        assertThat(registry.get("ome.engine.match").tags("command", "place").timer().totalTime(java.util.concurrent.TimeUnit.NANOSECONDS))
                .isPositive();
    }

    @Test
    void journalFailuresAreCountedAndTheCounterExistsBeforeAnyFailure() {
        AtomicBoolean fail = new AtomicBoolean(false);
        SymbolSequencer s = new SymbolSequencer(new MatchingEngine(BTC), 100, c -> {
            if (fail.get()) {
                throw new IllegalStateException("db down");
            }
        }, System::currentTimeMillis);
        sequencers.add(s);
        s.setMetrics(new MicrometerSequencerMetrics(registry, List.of(BTC)));

        assertThat(registry.get("ome.sequencer.journal.failures").tag("symbol", BTC).counter().count()).isZero();

        fail.set(true);
        assertThatThrownBy(() -> s.submit(new OrderCommand.Place(limit(1, Side.BUY))).join()).hasRootCauseMessage("db down");
        assertThat(registry.get("ome.sequencer.journal.failures").tag("symbol", BTC).counter().count()).isEqualTo(1);
        assertThat(registry.find("ome.engine.match").timer()).as("nothing reached the engine").isNull();
    }

    @Test
    void engineEventsBecomeBusinessCounters() {
        EngineEventMetrics metrics = new EngineEventMetrics(registry);
        MatchingEngine engine = new MatchingEngine(BTC, new IdGenerator(), () -> 0L);
        Order maker = limit(1, Side.SELL);
        metrics.onProcessed(new OrderCommand.Place(maker), engine.process(maker));
        Order taker = limit(2, Side.BUY);
        metrics.onProcessed(new OrderCommand.Place(taker), engine.process(taker));
        Order market = Order.market(3, "acc", BTC, Side.BUY, 1, 0); // empty book → cancelled remainder
        metrics.onProcessed(new OrderCommand.Place(market), engine.process(market));
        Order bad = Order.limit(4, "acc", BTC, Side.BUY, 0, 1, 0);  // engine-level rejection
        metrics.onProcessed(new OrderCommand.Place(bad), engine.process(bad));

        assertThat(registry.get("ome.orders.accepted").tags("symbol", BTC, "type", "LIMIT").counter().count()).isEqualTo(2);
        assertThat(registry.get("ome.orders.accepted").tags("symbol", BTC, "type", "MARKET").counter().count()).isEqualTo(1);
        assertThat(registry.get("ome.trades").tag("symbol", BTC).counter().count()).isEqualTo(1);
        assertThat(registry.get("ome.orders.cancelled").tags("reason", "UNFILLED_REMAINDER").counter().count()).isEqualTo(1);
        assertThat(registry.get("ome.orders.rejected").tags("reason", "INVALID_PRICE").counter().count()).isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void healthIsUpWithDetailsThenDownWhenASequencerStopsOrHistoryFallsBehind() {
        SequencerManager manager = new SequencerManager(new EngineRegistry(List.of(BTC, "ETH-USD")), 100);
        managers.add(manager);
        ProjectionWriter projection = mock(ProjectionWriter.class);
        EngineHealthIndicator indicator = new EngineHealthIndicator(manager, projection, 1_000);

        when(projection.lag()).thenReturn(5L);
        Health up = indicator.health();
        assertThat(up.getStatus()).isEqualTo(Status.UP);
        assertThat(up.getDetails()).containsEntry("projectionLag", 5L);
        assertThat((Map<String, Object>) ((Map<String, Object>) up.getDetails().get("symbols")).get(BTC))
                .containsEntry("running", true).containsEntry("queueSize", 0);

        when(projection.lag()).thenReturn(1_000L);
        Health behind = indicator.health();
        assertThat(behind.getStatus()).isEqualTo(Status.DOWN);
        assertThat(behind.getDetails().get("reason").toString()).contains("falling behind");

        when(projection.lag()).thenReturn(0L);
        manager.sequencer("ETH-USD").shutdown(Duration.ofSeconds(5));
        Health stopped = indicator.health();
        assertThat(stopped.getStatus()).isEqualTo(Status.DOWN);
        assertThat(stopped.getDetails().get("reason").toString()).contains("stopped");
    }
}
