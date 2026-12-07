package com.ome.api.controller;

import com.ome.api.dto.InstrumentResponse;
import com.ome.api.dto.OrderBookResponse;
import com.ome.api.dto.ReferencePriceResponse;
import com.ome.api.dto.TradeResponse;
import com.ome.api.mapper.DtoMapper;
import com.ome.exception.InstrumentNotFoundException;
import com.ome.marketdata.ReferencePriceService;
import com.ome.service.MarketDataService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Public market data: no authentication required. */
@RestController
@RequestMapping("/api")
public class MarketDataController {

    private final MarketDataService marketData;
    private final ReferencePriceService referencePrices;
    private final DtoMapper mapper;

    public MarketDataController(MarketDataService marketData, ReferencePriceService referencePrices, DtoMapper mapper) {
        this.marketData = marketData;
        this.referencePrices = referencePrices;
        this.mapper = mapper;
    }

    /** Real-world reference (index) price: the anchor for the price band and the market maker. */
    @GetMapping("/reference/{symbol}")
    public ReferencePriceResponse referencePrice(@PathVariable String symbol) {
        marketData.instrument(symbol); // 404 for unknown symbols
        return referencePrices.current(symbol).map(mapper::toResponse)
                .orElseThrow(() -> new InstrumentNotFoundException(symbol));
    }

    @GetMapping("/instruments")
    public List<InstrumentResponse> instruments() {
        return marketData.instruments();
    }

    @GetMapping("/instruments/{symbol}")
    public InstrumentResponse instrument(@PathVariable String symbol) {
        return marketData.instrument(symbol);
    }

    @GetMapping("/orderbook/{symbol}")
    public OrderBookResponse orderBook(@PathVariable String symbol,
                                       @RequestParam(defaultValue = "20") @Min(1) @Max(500) int depth) {
        return marketData.orderBook(symbol, depth);
    }

    @GetMapping("/trades/{symbol}")
    public List<TradeResponse> trades(@PathVariable String symbol,
                                      @RequestParam(defaultValue = "50") @Min(1) @Max(1000) int limit) {
        return marketData.recentTrades(symbol, limit);
    }
}
