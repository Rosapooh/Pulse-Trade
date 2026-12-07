package com.ome.validation;

import com.ome.domain.Instrument;
import com.ome.domain.InstrumentRegistry;
import com.ome.domain.RiskLimits;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.exception.ErrorCode;
import com.ome.exception.OrderRejectedException;
import com.ome.exception.ValidationError;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class RiskCheckerTest {

    // BTC-USD: tick 0.01, lot 0.0001; max 10 BTC, max $500,000 notional, ±10% band
    private final Instrument btc = new Instrument("BTC-USD", new BigDecimal("0.01"), new BigDecimal("0.0001"),
            new RiskLimits(new BigDecimal("10"), new BigDecimal("500000"), new BigDecimal("10")));
    private final OrderValidator validator = new OrderValidator(new InstrumentRegistry(List.of(btc)));
    private final RiskChecker risk = new RiskChecker();

    /** Last trade at $50,000.00 = 5,000,000 ticks. */
    private static final Long LAST = 5_000_000L;

    private ValidatedOrder limit(String price, String qty) {
        return validator.validate(new OrderRequest("alice", "BTC-USD", Side.BUY, OrderType.LIMIT, null,
                new BigDecimal(price), new BigDecimal(qty)));
    }

    private ValidatedOrder market(String qty) {
        return validator.validate(new OrderRequest("alice", "BTC-USD", Side.BUY, OrderType.MARKET, null,
                null, new BigDecimal(qty)));
    }

    private List<ErrorCode> violations(ValidatedOrder order, Long last) {
        OrderRejectedException ex = catchThrowableOfType(OrderRejectedException.class, () -> risk.check(order, last));
        assertThat(ex).as("expected risk rejection").isNotNull();
        assertThat(ex.stage()).isEqualTo(OrderRejectedException.Stage.RISK);
        return ex.errors().stream().map(ValidationError::code).toList();
    }

    @Test
    void orderWithinAllLimitsPasses() {
        assertThatCode(() -> risk.check(limit("50000", "1"), LAST)).doesNotThrowAnyException();
    }

    @Test
    void quantityAtLimitPassesAboveFails() {
        assertThatCode(() -> risk.check(limit("100", "10"), null)).doesNotThrowAnyException();
        assertThat(violations(limit("100", "10.0001"), null)).containsExactly(ErrorCode.MAX_QUANTITY_EXCEEDED);
    }

    @Test
    void notionalAboveLimitFails() {
        // 50,000 × 10.01 would also breach quantity, so use 9 × 60,000 = 540,000 with no last price (no band)
        assertThat(violations(limit("60000", "9"), null)).containsExactly(ErrorCode.MAX_NOTIONAL_EXCEEDED);
    }

    @Test
    void notionalAtLimitPasses() {
        assertThatCode(() -> risk.check(limit("50000", "10"), null)).doesNotThrowAnyException(); // exactly 500,000
    }

    @Test
    void priceBandIsInclusiveOnBothSides() {
        assertThatCode(() -> risk.check(limit("55000", "1"), LAST)).doesNotThrowAnyException(); // +10%
        assertThatCode(() -> risk.check(limit("45000", "1"), LAST)).doesNotThrowAnyException(); // -10%
        assertThat(violations(limit("55000.01", "1"), LAST)).containsExactly(ErrorCode.PRICE_OUTSIDE_BAND);
        assertThat(violations(limit("44999.99", "1"), LAST)).containsExactly(ErrorCode.PRICE_OUTSIDE_BAND);
    }

    @Test
    void priceBandIsSkippedBeforeFirstTrade() {
        assertThatCode(() -> risk.check(limit("1", "1"), null)).doesNotThrowAnyException();
    }

    @Test
    void marketOrderNotionalUsesLastPrice() {
        assertThatCode(() -> risk.check(market("9"), LAST)).doesNotThrowAnyException();          // 450,000
        assertThat(violations(market("10"), 5_500_000L)).containsExactly(ErrorCode.MAX_NOTIONAL_EXCEEDED); // 550,000
    }

    @Test
    void marketOrderSkipsNotionalWithoutReferencePriceButStillChecksQuantity() {
        assertThatCode(() -> risk.check(market("10"), null)).doesNotThrowAnyException();
        assertThat(violations(market("11"), null)).containsExactly(ErrorCode.MAX_QUANTITY_EXCEEDED);
    }

    @Test
    void reportsEveryBreachedLimit() {
        assertThat(violations(limit("100000", "20"), LAST)).containsExactlyInAnyOrder(
                ErrorCode.MAX_QUANTITY_EXCEEDED, ErrorCode.MAX_NOTIONAL_EXCEEDED, ErrorCode.PRICE_OUTSIDE_BAND);
    }

    @Test
    void instrumentWithoutLimitsAcceptsAnything() {
        Instrument free = new Instrument("FREE", new BigDecimal("0.01"), new BigDecimal("1"));
        ValidatedOrder huge = new OrderValidator(new InstrumentRegistry(List.of(free))).validate(
                new OrderRequest("a", "FREE", Side.SELL, OrderType.LIMIT, null, new BigDecimal("999999"), new BigDecimal("1000000")));

        assertThatCode(() -> risk.check(huge, 1L)).doesNotThrowAnyException();
    }
}
