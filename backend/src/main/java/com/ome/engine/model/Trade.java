package com.ome.engine.model;

/**
 * An execution between a resting (maker) order and an incoming (taker) order.
 * The trade price is always the maker's price.
 */
public record Trade(
        long tradeId,
        String symbol,
        long price,
        long quantity,
        long makerOrderId,
        long takerOrderId,
        Side takerSide,
        long timestamp
) {
    public long buyOrderId() {
        return takerSide == Side.BUY ? takerOrderId : makerOrderId;
    }

    public long sellOrderId() {
        return takerSide == Side.SELL ? takerOrderId : makerOrderId;
    }
}
