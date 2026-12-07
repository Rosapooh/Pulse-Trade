package com.ome.monitoring;

import com.ome.engine.MatchResult;
import com.ome.engine.event.EngineEvent;
import com.ome.engine.event.OrderAcceptedEvent;
import com.ome.engine.event.OrderCancelledEvent;
import com.ome.engine.event.OrderRejectedEvent;
import com.ome.engine.event.TradeExecutedEvent;
import com.ome.sequencer.EngineListener;
import com.ome.sequencer.OrderCommand;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Business counters from engine events (runs as an engine listener):
 * <pre>
 * ome_orders_accepted_total{symbol,type}
 * ome_orders_rejected_total{symbol,reason}     engine-level rejections (should stay ~0)
 * ome_orders_cancelled_total{symbol,reason}    USER_REQUESTED | UNFILLED_REMAINDER | FOK_NOT_FILLABLE
 * ome_trades_total{symbol}
 * </pre>
 * Validation/risk refusals never reach the engine; see http_server_requests by status code.
 */
public class EngineEventMetrics implements EngineListener {

    private final MeterRegistry registry;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();

    public EngineEventMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void onProcessed(OrderCommand command, MatchResult result) {
        for (EngineEvent event : result.events()) {
            switch (event) {
                case OrderAcceptedEvent e -> count("ome.orders.accepted", "Orders accepted by the engine",
                        e.symbol(), "type", e.type().name());
                case OrderRejectedEvent e -> count("ome.orders.rejected", "Orders rejected by the engine",
                        e.symbol(), "reason", e.reason().name());
                case OrderCancelledEvent e -> count("ome.orders.cancelled", "Orders cancelled (by user or engine)",
                        e.symbol(), "reason", e.reason().name());
                case TradeExecutedEvent e -> count("ome.trades", "Trades executed", e.symbol(), null, null);
                default -> { }
            }
        }
    }

    private void count(String name, String description, String symbol, String tagKey, String tagValue) {
        String key = name + '|' + symbol + '|' + tagValue;
        counters.computeIfAbsent(key, k -> {
            Counter.Builder b = Counter.builder(name).description(description).tag("symbol", symbol);
            if (tagKey != null) {
                b.tag(tagKey, tagValue);
            }
            return b.register(registry);
        }).increment();
    }
}
