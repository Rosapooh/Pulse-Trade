package com.ome.service;

import com.ome.api.dto.InstrumentResponse;
import com.ome.api.dto.OrderBookResponse;
import com.ome.api.dto.TradeResponse;
import com.ome.api.mapper.DtoMapper;
import com.ome.domain.InstrumentRegistry;
import com.ome.engine.book.OrderBookSnapshot;
import com.ome.sequencer.SequencerManager;
import com.ome.sequencer.SymbolSequencer;
import com.ome.store.TradeStore;

import java.time.Duration;
import java.util.List;

/** Public, read-only market data: instruments, order book and recent trades. */
public class MarketDataService {

    private final InstrumentRegistry instruments;
    private final SequencerManager sequencers;
    private final TradeStore tradeStore;
    private final DtoMapper mapper;
    private final EngineCalls engine;

    public MarketDataService(InstrumentRegistry instruments, SequencerManager sequencers, TradeStore tradeStore,
                             DtoMapper mapper, Duration engineTimeout) {
        this.instruments = instruments;
        this.sequencers = sequencers;
        this.tradeStore = tradeStore;
        this.mapper = mapper;
        this.engine = new EngineCalls(engineTimeout);
    }

    public List<InstrumentResponse> instruments() {
        return instruments.all().stream().map(mapper::toResponse).toList();
    }

    public InstrumentResponse instrument(String symbol) {
        return mapper.toResponse(instruments.get(symbol));
    }

    /** L2 snapshot plus the engine sequence it reflects, read atomically on the engine thread. */
    public OrderBookResponse orderBook(String symbol, int depth) {
        instruments.get(symbol); // 404 for unknown symbols
        SymbolSequencer sequencer = sequencers.sequencer(symbol);
        SequencedSnapshot s = engine.await(sequencer.query(e ->
                new SequencedSnapshot(e.snapshot(depth), sequencer.processedCount())), symbol);
        return mapper.toBook(symbol, s.sequence(), s.snapshot().bids(), s.snapshot().asks());
    }

    public List<TradeResponse> recentTrades(String symbol, int limit) {
        instruments.get(symbol);
        return mapper.toTradeResponses(tradeStore.recent(symbol, limit));
    }

    private record SequencedSnapshot(OrderBookSnapshot snapshot, long sequence) {
    }
}
