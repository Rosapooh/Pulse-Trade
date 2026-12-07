package com.ome.marketmaker;

import com.ome.domain.Instrument;
import com.ome.engine.model.Side;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/** Builds the market maker's quotes around a reference price. Pure and deterministic. */
public final class QuoteLadder {

    private static final BigDecimal BPS = BigDecimal.valueOf(10_000);

    private QuoteLadder() {
    }

    /** One resting order the market maker wants on the book. */
    public record Quote(Side side, BigDecimal price, BigDecimal quantity) {
    }

    /**
     * {@code levels} bids below and asks above the reference:
     * <pre>
     *   bid[i] = reference × (1 − (spreadBps + i × stepBps) / 10 000), rounded DOWN to a tick
     *   ask[i] = reference × (1 + (spreadBps + i × stepBps) / 10 000), rounded UP to a tick
     *   size[i] = baseQuantity × (1 + i / 2), rounded down to a lot   (deeper levels are bigger)
     * </pre>
     * Prices are forced strictly apart by at least one tick, so a coarse tick never merges levels,
     * and bids always stay below asks.
     */
    public static List<Quote> build(BigDecimal reference, Instrument instrument, int levels,
                                    BigDecimal spreadBps, BigDecimal stepBps, BigDecimal baseQuantity) {
        List<Quote> quotes = new ArrayList<>(2 * levels);
        BigDecimal tick = instrument.tickSize();
        BigDecimal previousBid = null;
        BigDecimal previousAsk = null;
        for (int i = 0; i < levels; i++) {
            BigDecimal offset = spreadBps.add(stepBps.multiply(BigDecimal.valueOf(i))).divide(BPS, MathContext.DECIMAL64);
            BigDecimal bid = instrument.roundToTick(reference.multiply(BigDecimal.ONE.subtract(offset)), RoundingMode.DOWN);
            BigDecimal ask = instrument.roundToTick(reference.multiply(BigDecimal.ONE.add(offset)), RoundingMode.UP);
            if (previousBid != null && bid.compareTo(previousBid.subtract(tick)) > 0) {
                bid = previousBid.subtract(tick);
            }
            if (previousAsk != null && ask.compareTo(previousAsk.add(tick)) < 0) {
                ask = previousAsk.add(tick);
            }
            if (bid.compareTo(ask) >= 0) {
                ask = bid.add(tick);
            }
            BigDecimal quantity = instrument.roundDownToLot(
                    baseQuantity.multiply(BigDecimal.ONE.add(BigDecimal.valueOf(i).divide(BigDecimal.TWO))));
            if (bid.signum() > 0 && quantity.signum() > 0) {
                quotes.add(new Quote(Side.BUY, bid, quantity));
            }
            if (quantity.signum() > 0) {
                quotes.add(new Quote(Side.SELL, ask, quantity));
            }
            previousBid = bid;
            previousAsk = ask;
        }
        return quotes;
    }
}
