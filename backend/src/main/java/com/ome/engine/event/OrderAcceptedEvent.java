package com.ome.engine.event;

import com.ome.engine.model.Order;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;

/** The order passed engine checks and entered matching. */
public record OrderAcceptedEvent(
        long orderId,
        String accountId,
        String symbol,
        Side side,
        OrderType type,
        TimeInForce timeInForce,
        long price,
        long quantity,
        long timestamp
) implements EngineEvent {

    public static OrderAcceptedEvent of(Order o, long timestamp) {
        return new OrderAcceptedEvent(o.orderId(), o.accountId(), o.symbol(), o.side(), o.type(),
                o.timeInForce(), o.price(), o.quantity(), timestamp);
    }
}
