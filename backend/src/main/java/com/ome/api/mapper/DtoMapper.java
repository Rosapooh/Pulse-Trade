package com.ome.api.mapper;

import com.ome.api.dto.InstrumentResponse;
import com.ome.api.dto.OrderBookResponse;
import com.ome.api.dto.OrderResponse;
import com.ome.api.dto.PriceLevelResponse;
import com.ome.api.dto.ReferencePriceResponse;
import com.ome.api.dto.TradeResponse;
import com.ome.domain.Instrument;
import com.ome.domain.InstrumentRegistry;
import com.ome.engine.book.LevelView;
import com.ome.engine.event.BookUpdatedEvent;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.Trade;
import com.ome.marketdata.ReferencePrice;
import com.ome.store.OrderView;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Converts engine units (ticks/lots) into API DTOs (decimals). Stateless and thread-safe. */
public class DtoMapper {

    /** Average fill price precision: tick decimals + this many digits. */
    static final int AVG_PRICE_EXTRA_DIGITS = 6;

    private final InstrumentRegistry instruments;

    public DtoMapper(InstrumentRegistry instruments) {
        this.instruments = instruments;
    }

    public OrderResponse toResponse(OrderView v) {
        Instrument i = instruments.get(v.symbol());
        BigDecimal avg = null;
        if (v.filledQuantity() > 0) {
            // VWAP = Σ(price × qty) / Σqty, shown with AVG_PRICE_EXTRA_DIGITS more decimals than the tick.
            BigDecimal notional = BigDecimal.valueOf(v.filledValue()).multiply(i.tickSize());
            int scale = Math.max(i.tickSize().scale(), 0) + AVG_PRICE_EXTRA_DIGITS;
            avg = Instrument.normalize(notional.divide(BigDecimal.valueOf(v.filledQuantity()), scale, RoundingMode.HALF_EVEN));
        }
        return new OrderResponse(
                v.orderId(), v.symbol(), v.side(), v.type(), v.timeInForce(),
                v.type() == OrderType.MARKET ? null : i.fromTicks(v.price()),
                i.fromLots(v.quantity()),
                i.fromLots(v.filledQuantity()),
                i.fromLots(v.remainingQuantity()),
                avg,
                v.status(), v.cancelReason(),
                Instant.ofEpochMilli(v.createdAt()), Instant.ofEpochMilli(v.updatedAt()));
    }

    public TradeResponse toResponse(Trade t) {
        Instrument i = instruments.get(t.symbol());
        return new TradeResponse(t.tradeId(), t.symbol(), i.fromTicks(t.price()), i.fromLots(t.quantity()),
                t.takerSide(), Instant.ofEpochMilli(t.timestamp()));
    }

    public List<TradeResponse> toTradeResponses(List<Trade> trades) {
        return trades.stream().map(this::toResponse).toList();
    }

    public OrderBookResponse toBook(String symbol, long sequence, List<LevelView> bids, List<LevelView> asks) {
        Instrument i = instruments.get(symbol);
        return new OrderBookResponse(symbol, sequence,
                bids.stream().map(l -> level(i, l.price(), l.quantity(), l.orderCount())).toList(),
                asks.stream().map(l -> level(i, l.price(), l.quantity(), l.orderCount())).toList());
    }

    /** Builds a book delta from the level updates of one engine command. */
    public OrderBookResponse toBookDelta(String symbol, long sequence, List<BookUpdatedEvent> updates) {
        Instrument i = instruments.get(symbol);
        List<PriceLevelResponse> bids = new ArrayList<>();
        List<PriceLevelResponse> asks = new ArrayList<>();
        for (BookUpdatedEvent u : updates) {
            (u.side() == Side.BUY ? bids : asks).add(level(i, u.price(), u.quantity(), u.orderCount()));
        }
        return new OrderBookResponse(symbol, sequence, bids, asks);
    }

    public InstrumentResponse toResponse(Instrument i) {
        return new InstrumentResponse(i.symbol(), i.tickSize(), i.lotSize(), instruments.status(i.symbol()),
                i.riskLimits().maxOrderQuantity(), i.riskLimits().maxOrderNotional(), i.riskLimits().priceBandPercent());
    }

    public ReferencePriceResponse toResponse(ReferencePrice r) {
        return new ReferencePriceResponse(r.symbol(), Instrument.normalize(r.price()), r.source(), r.timestamp(), r.stale());
    }

    private static PriceLevelResponse level(Instrument i, long priceTicks, long qtyLots, int orderCount) {
        return new PriceLevelResponse(i.fromTicks(priceTicks), i.fromLots(qtyLots), orderCount);
    }
}
