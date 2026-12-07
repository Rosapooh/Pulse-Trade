package com.ome.validation;

import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;

import java.math.BigDecimal;

/**
 * An order as a client expresses it: decimal price and quantity, possibly incomplete or
 * invalid. The API layer (Phase 5) maps its JSON DTO onto this; nothing here is trusted yet.
 *
 * @param price       required for LIMIT, must be {@code null} for MARKET
 * @param timeInForce optional; defaults to GTC for LIMIT and IOC for MARKET
 */
public record OrderRequest(
        String accountId,
        String symbol,
        Side side,
        OrderType type,
        TimeInForce timeInForce,
        BigDecimal price,
        BigDecimal quantity
) {
}
