package com.ome.sequencer;

import com.ome.engine.model.Order;

import java.util.Objects;

/**
 * An input to the matching engine. Commands are the unit of sequencing, and (from Phase 6)
 * of journaling: replaying the same commands in the same order rebuilds the same book.
 */
public sealed interface OrderCommand permits OrderCommand.Place, OrderCommand.Cancel {

    String symbol();

    /** Submit a new order. */
    record Place(Order order) implements OrderCommand {
        public Place {
            Objects.requireNonNull(order, "order");
        }

        @Override
        public String symbol() {
            return order.symbol();
        }
    }

    /** Cancel a resting order. */
    record Cancel(String symbol, long orderId) implements OrderCommand {
        public Cancel {
            Objects.requireNonNull(symbol, "symbol");
        }
    }
}
