package com.ome.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * A tradable symbol and its trading rules.
 *
 * <p>This is the single place where decimal prices/quantities (API) are converted to the
 * integer ticks/lots the engine uses:
 * <pre>
 *   ticks = price    / tickSize     e.g. 65000.25 / 0.01   = 6_500_025
 *   lots  = quantity / lotSize      e.g. 0.5      / 0.0001 = 5_000
 * </pre>
 */
public record Instrument(
        String symbol,
        BigDecimal tickSize,
        BigDecimal lotSize,
        RiskLimits riskLimits
) {
    public Instrument {
        Objects.requireNonNull(symbol, "symbol");
        requirePositive(tickSize, "tickSize");
        requirePositive(lotSize, "lotSize");
        riskLimits = riskLimits == null ? RiskLimits.NONE : riskLimits;
        tickSize = tickSize.stripTrailingZeros();
        lotSize = lotSize.stripTrailingZeros();
    }

    public Instrument(String symbol, BigDecimal tickSize, BigDecimal lotSize) {
        this(symbol, tickSize, lotSize, RiskLimits.NONE);
    }

    // ---- price <-> ticks ----

    public boolean isTickAligned(BigDecimal price) {
        return isMultiple(price, tickSize);
    }

    /**
     * @throws IllegalArgumentException if the price is not a whole number of ticks
     * @throws ArithmeticException      if the tick count does not fit in a {@code long}
     */
    public long toTicks(BigDecimal price) {
        return toUnits(price, tickSize, "price");
    }

    public BigDecimal fromTicks(long ticks) {
        return normalize(tickSize.multiply(BigDecimal.valueOf(ticks)));
    }

    /**
     * Removes trailing zeros but never produces a negative scale: 50000.00 → 50000 (not 5E+4),
     * 0.50 → 0.5. Keeps {@code equals}/{@code toString} predictable for callers.
     */
    public static BigDecimal normalize(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    /** Rounds a price to a whole number of ticks (e.g. a reference price from an external feed). */
    public BigDecimal roundToTick(BigDecimal price, RoundingMode mode) {
        return normalize(price.divide(tickSize, 0, mode).multiply(tickSize));
    }

    /** Rounds a quantity down to a whole number of lots (never above what was asked for). */
    public BigDecimal roundDownToLot(BigDecimal quantity) {
        return normalize(quantity.divide(lotSize, 0, RoundingMode.DOWN).multiply(lotSize));
    }

    // ---- quantity <-> lots ----

    public boolean isLotAligned(BigDecimal quantity) {
        return isMultiple(quantity, lotSize);
    }

    public long toLots(BigDecimal quantity) {
        return toUnits(quantity, lotSize, "quantity");
    }

    public BigDecimal fromLots(long lots) {
        return normalize(lotSize.multiply(BigDecimal.valueOf(lots)));
    }

    // ---- helpers ----

    private static boolean isMultiple(BigDecimal value, BigDecimal unit) {
        return value.remainder(unit).signum() == 0;
    }

    private static long toUnits(BigDecimal value, BigDecimal unit, String name) {
        if (!isMultiple(value, unit)) {
            throw new IllegalArgumentException(name + " " + value.toPlainString()
                    + " is not a multiple of " + unit.toPlainString());
        }
        return value.divide(unit).longValueExact();
    }

    private static void requirePositive(BigDecimal v, String name) {
        Objects.requireNonNull(v, name);
        if (v.signum() <= 0) {
            throw new IllegalArgumentException(name + " must be positive: " + v);
        }
    }
}
