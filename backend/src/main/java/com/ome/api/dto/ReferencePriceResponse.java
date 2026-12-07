package com.ome.api.dto;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Real-world reference ("index") price: GET /api/reference/{symbol} and /topic/reference.{symbol}.
 *
 * @param source "coinbase" (live) or "configured" (fallback)
 * @param stale  true if the live feed hasn't updated recently
 */
public record ReferencePriceResponse(String symbol, BigDecimal price, String source, Instant timestamp, boolean stale) {
}
