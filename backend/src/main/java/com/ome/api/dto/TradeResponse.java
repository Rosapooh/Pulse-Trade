package com.ome.api.dto;

import com.ome.engine.model.Side;

import java.math.BigDecimal;
import java.time.Instant;

/** A public trade print. Also the payload of /topic/trades.{symbol}. */
public record TradeResponse(
        long tradeId,
        String symbol,
        BigDecimal price,
        BigDecimal quantity,
        Side takerSide,
        Instant timestamp
) {
}
