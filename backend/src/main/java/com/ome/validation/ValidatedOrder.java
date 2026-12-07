package com.ome.validation;

import com.ome.domain.Instrument;
import com.ome.engine.model.Order;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;

/**
 * An order that passed validation, already converted to engine units.
 * Can only be created by {@link OrderValidator}.
 *
 * @param priceTicks price in ticks; 0 for MARKET orders
 */
public record ValidatedOrder(
        Instrument instrument,
        String accountId,
        Side side,
        OrderType type,
        TimeInForce timeInForce,
        long priceTicks,
        long quantityLots
) {
    public String symbol() {
        return instrument.symbol();
    }

    public boolean isMarket() {
        return type == OrderType.MARKET;
    }

    /** Builds the engine order once an id has been assigned. */
    public Order toOrder(long orderId, long timestamp) {
        return isMarket()
                ? Order.market(orderId, accountId, symbol(), side, quantityLots, timeInForce, timestamp)
                : Order.limit(orderId, accountId, symbol(), side, priceTicks, quantityLots, timeInForce, timestamp);
    }
}
