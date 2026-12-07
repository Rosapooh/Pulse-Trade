package com.ome.marketmaker;

import com.ome.domain.Instrument;
import com.ome.engine.model.Side;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class QuoteLogicTest {

    private static final Instrument BTC = new Instrument("BTC-USD", new BigDecimal("0.01"), new BigDecimal("0.0001"));

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private static List<QuoteLadder.Quote> ladder(String reference) {
        return QuoteLadder.build(bd(reference), BTC, 5, bd("2"), bd("3"), bd("0.05"));
    }

    @Test
    void quotesBothSidesAroundTheReferenceWithGrowingSize() {
        List<QuoteLadder.Quote> q = ladder("90000");
        List<QuoteLadder.Quote> bids = q.stream().filter(x -> x.side() == Side.BUY).toList();
        List<QuoteLadder.Quote> asks = q.stream().filter(x -> x.side() == Side.SELL).toList();

        // 2 bp from 90,000 = 18; then 3 bp (27) per level
        assertThat(bids).extracting(QuoteLadder.Quote::price)
                .containsExactly(bd("89982"), bd("89955"), bd("89928"), bd("89901"), bd("89874"));
        assertThat(asks).extracting(QuoteLadder.Quote::price)
                .containsExactly(bd("90018"), bd("90045"), bd("90072"), bd("90099"), bd("90126"));
        assertThat(bids).extracting(QuoteLadder.Quote::quantity)
                .containsExactly(bd("0.05"), bd("0.075"), bd("0.1"), bd("0.125"), bd("0.15"));
    }

    @Test
    void pricesAreOnTheTickGridAndRoundedAwayFromTheReference() {
        List<QuoteLadder.Quote> q = ladder("91234.567");
        for (QuoteLadder.Quote quote : q) {
            assertThat(BTC.isTickAligned(quote.price())).as(quote.toString()).isTrue();
            assertThat(BTC.isLotAligned(quote.quantity())).isTrue();
        }
        BigDecimal bestBid = q.get(0).price();
        BigDecimal bestAsk = q.get(1).price();
        assertThat(bestBid).isLessThan(bd("91234.567")); // bids rounded down, asks up: never inside the spread
        assertThat(bestAsk).isGreaterThan(bd("91234.567"));
    }

    @Test
    void coarseTicksStillGiveDistinctLevelsAndNeverCross() {
        Instrument coarse = new Instrument("X", new BigDecimal("100"), BigDecimal.ONE);
        List<QuoteLadder.Quote> q = QuoteLadder.build(bd("1000"), coarse, 4, bd("1"), bd("1"), bd("1"));
        List<BigDecimal> bids = q.stream().filter(x -> x.side() == Side.BUY).map(QuoteLadder.Quote::price).toList();
        List<BigDecimal> asks = q.stream().filter(x -> x.side() == Side.SELL).map(QuoteLadder.Quote::price).toList();

        assertThat(bids).doesNotHaveDuplicates().isSortedAccordingTo((a, b) -> b.compareTo(a));
        assertThat(asks).doesNotHaveDuplicates().isSorted();
        assertThat(bids.getFirst()).isLessThan(asks.getFirst());
    }

    @Test
    void reconcilerKeepsExactQuotesCancelsTheRestAndPlacesWhatIsMissing() {
        List<QuoteLadder.Quote> desired = List.of(
                new QuoteLadder.Quote(Side.BUY, bd("100"), bd("1")),
                new QuoteLadder.Quote(Side.BUY, bd("99"), bd("2")),
                new QuoteLadder.Quote(Side.SELL, bd("101"), bd("1")));
        List<QuoteReconciler.Resting> resting = List.of(
                new QuoteReconciler.Resting(1, Side.BUY, bd("100.00"), bd("1.0")),  // exact (formatting differs): keep
                new QuoteReconciler.Resting(2, Side.BUY, bd("99"), bd("0.5")),      // partially filled: cancel
                new QuoteReconciler.Resting(3, Side.SELL, bd("102"), bd("1")),      // stale price: cancel
                new QuoteReconciler.Resting(4, Side.BUY, bd("100"), bd("1")));      // duplicate of 1: cancel

        QuoteReconciler.Plan plan = QuoteReconciler.plan(resting, desired);

        assertThat(plan.cancel()).containsExactly(2L, 3L, 4L);
        assertThat(plan.place()).containsExactly(
                new QuoteLadder.Quote(Side.BUY, bd("99"), bd("2")),
                new QuoteLadder.Quote(Side.SELL, bd("101"), bd("1")));
    }

    @Test
    void reconcilerDoesNothingWhenTheBookAlreadyMatches() {
        List<QuoteLadder.Quote> desired = ladder("90000");
        List<QuoteReconciler.Resting> resting = new java.util.ArrayList<>();
        long id = 1;
        for (QuoteLadder.Quote q : desired) {
            resting.add(new QuoteReconciler.Resting(id++, q.side(), q.price(), q.quantity()));
        }
        assertThat(QuoteReconciler.plan(resting, desired).isEmpty()).isTrue();
    }
}
