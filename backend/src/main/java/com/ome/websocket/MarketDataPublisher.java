package com.ome.websocket;

import com.ome.api.mapper.DtoMapper;
import com.ome.engine.MatchResult;
import com.ome.engine.event.BookUpdatedEvent;
import com.ome.engine.model.Trade;
import com.ome.sequencer.EngineListener;
import com.ome.sequencer.OrderCommand;
import com.ome.sequencer.SequencerManager;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

import java.util.List;

/**
 * Publishes public market data after every engine command:
 * <ul>
 *   <li>{@code /topic/orderbook.{symbol}}: one delta per command with every changed level</li>
 *   <li>{@code /topic/trades.{symbol}}: one message per trade</li>
 * </ul>
 * Runs on the engine thread, so messages for a symbol are published in engine order.
 */
public class MarketDataPublisher implements EngineListener {

    public static final String ORDERBOOK_TOPIC = "/topic/orderbook.";
    public static final String TRADES_TOPIC = "/topic/trades.";

    private final SimpMessageSendingOperations messaging;
    private final SequencerManager sequencers;
    private final DtoMapper mapper;

    public MarketDataPublisher(SimpMessageSendingOperations messaging, SequencerManager sequencers, DtoMapper mapper) {
        this.messaging = messaging;
        this.sequencers = sequencers;
        this.mapper = mapper;
    }

    @Override
    public void onProcessed(OrderCommand command, MatchResult result) {
        String symbol = command.symbol();

        List<BookUpdatedEvent> bookUpdates = result.eventsOf(BookUpdatedEvent.class);
        if (!bookUpdates.isEmpty()) {
            // Read on the engine thread right after this command was counted: matches the
            // sequence a concurrent REST snapshot would report.
            long sequence = sequencers.sequencer(symbol).processedCount();
            messaging.convertAndSend(ORDERBOOK_TOPIC + symbol, mapper.toBookDelta(symbol, sequence, bookUpdates));
        }

        for (Trade trade : result.trades()) {
            messaging.convertAndSend(TRADES_TOPIC + symbol, mapper.toResponse(trade));
        }
    }
}
