package com.ome.marketmaker;

import com.ome.engine.model.Side;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Works out the smallest set of changes from the quotes on the book to the desired quotes.
 * An existing order is kept only if it is still exactly a desired quote (same side, price and
 * remaining size); otherwise it is cancelled and the desired quote placed. Pure.
 */
public final class QuoteReconciler {

    private QuoteReconciler() {
    }

    /** A market-maker order currently resting on the book. */
    public record Resting(long orderId, Side side, BigDecimal price, BigDecimal remaining) {
    }

    public record Plan(List<Long> cancel, List<QuoteLadder.Quote> place) {
        public boolean isEmpty() {
            return cancel.isEmpty() && place.isEmpty();
        }
    }

    public static Plan plan(List<Resting> resting, List<QuoteLadder.Quote> desired) {
        List<Long> cancel = new ArrayList<>();
        Set<QuoteLadder.Quote> stillNeeded = new HashSet<>();
        for (QuoteLadder.Quote q : desired) {
            stillNeeded.add(normalized(q));
        }
        for (Resting r : resting) {
            QuoteLadder.Quote asQuote = normalized(new QuoteLadder.Quote(r.side(), r.price(), r.remaining()));
            if (!stillNeeded.remove(asQuote)) {
                cancel.add(r.orderId()); // stale price, partially filled, or a duplicate
            }
        }
        List<QuoteLadder.Quote> place = desired.stream().filter(q -> stillNeeded.contains(normalized(q))).toList();
        return new Plan(cancel, place);
    }

    /** "50000.10" and "50000.1" are the same quote. */
    private static QuoteLadder.Quote normalized(QuoteLadder.Quote q) {
        return new QuoteLadder.Quote(q.side(), q.price().stripTrailingZeros(), q.quantity().stripTrailingZeros());
    }
}
