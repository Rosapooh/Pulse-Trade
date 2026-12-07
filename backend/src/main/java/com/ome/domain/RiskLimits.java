package com.ome.domain;

import java.math.BigDecimal;

/**
 * Pre-trade risk limits for one instrument. A {@code null} field means "no limit".
 *
 * @param maxOrderQuantity largest allowed order size, in base units (e.g. BTC)
 * @param maxOrderNotional largest allowed price × quantity, in quote units (e.g. USD)
 * @param priceBandPercent max distance of a limit price from the last trade, in percent
 */
public record RiskLimits(
        BigDecimal maxOrderQuantity,
        BigDecimal maxOrderNotional,
        BigDecimal priceBandPercent
) {
    public static final RiskLimits NONE = new RiskLimits(null, null, null);

    public RiskLimits {
        requirePositiveOrNull(maxOrderQuantity, "maxOrderQuantity");
        requirePositiveOrNull(maxOrderNotional, "maxOrderNotional");
        requirePositiveOrNull(priceBandPercent, "priceBandPercent");
    }

    private static void requirePositiveOrNull(BigDecimal v, String name) {
        if (v != null && v.signum() <= 0) {
            throw new IllegalArgumentException(name + " must be positive: " + v);
        }
    }
}
