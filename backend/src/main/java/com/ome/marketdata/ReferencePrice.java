package com.ome.marketdata;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The real-world price of an instrument, used as the anchor for the price band risk check and
 * for the market maker's quotes (like an exchange's "index price").
 *
 * @param source "coinbase", or "configured" when falling back to the price in application.yml
 * @param stale  true if the live feed hasn't delivered a fresh price recently
 */
public record ReferencePrice(String symbol, BigDecimal price, String source, Instant timestamp, boolean stale) {
}
