package com.ome.store;

import com.ome.engine.MatchResult;
import com.ome.engine.event.EngineEvent;
import com.ome.engine.event.OrderAcceptedEvent;
import com.ome.engine.event.OrderCancelledEvent;
import com.ome.engine.event.OrderFilledEvent;

import java.util.LinkedHashSet;
import java.util.Set;

/** Ids of orders whose state changed in one engine result, in first-seen order. */
public final class AffectedOrders {

    private AffectedOrders() {
    }

    public static Set<Long> of(MatchResult result) {
        Set<Long> ids = new LinkedHashSet<>();
        for (EngineEvent event : result.events()) {
            switch (event) {
                case OrderAcceptedEvent e -> ids.add(e.orderId());
                case OrderFilledEvent e -> ids.add(e.orderId());
                case OrderCancelledEvent e -> ids.add(e.orderId());
                default -> { }
            }
        }
        return ids;
    }
}
