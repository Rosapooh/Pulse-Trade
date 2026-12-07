package com.ome.marketdata;

import java.math.BigDecimal;
import java.util.Optional;

/** A provider of live real-world prices. Implementations must not throw: failures return empty. */
public interface ReferencePriceSource {

    /** Short name shown to users, e.g. "coinbase". */
    String name();

    /** The current price, or empty if unavailable right now. */
    Optional<BigDecimal> fetch(String symbol);
}
