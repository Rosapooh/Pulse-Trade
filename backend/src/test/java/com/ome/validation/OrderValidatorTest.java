package com.ome.validation;

import com.ome.domain.Instrument;
import com.ome.domain.InstrumentRegistry;
import com.ome.engine.model.Order;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;
import com.ome.exception.ErrorCode;
import com.ome.exception.OrderRejectedException;
import com.ome.exception.ValidationError;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class OrderValidatorTest {

    private final InstrumentRegistry instruments = new InstrumentRegistry(List.of(
            new Instrument("BTC-USD", new BigDecimal("0.01"), new BigDecimal("0.0001"))));
    private final OrderValidator validator = new OrderValidator(instruments);

    private static OrderRequest limit(String price, String qty) {
        return new OrderRequest("alice", "BTC-USD", Side.BUY, OrderType.LIMIT, null, bd(price), bd(qty));
    }

    private static OrderRequest market(String qty, TimeInForce tif) {
        return new OrderRequest("alice", "BTC-USD", Side.SELL, OrderType.MARKET, tif, null, bd(qty));
    }

    private static BigDecimal bd(String s) {
        return s == null ? null : new BigDecimal(s);
    }

    private List<ValidationError> errorsFor(OrderRequest req) {
        OrderRejectedException ex = catchThrowableOfType(OrderRejectedException.class, () -> validator.validate(req));
        assertThat(ex).as("expected rejection").isNotNull();
        assertThat(ex.stage()).isEqualTo(OrderRejectedException.Stage.VALIDATION);
        return ex.errors();
    }

    private void assertSingleError(OrderRequest req, String field, ErrorCode code) {
        assertThat(errorsFor(req)).singleElement().satisfies(e -> {
            assertThat(e.field()).isEqualTo(field);
            assertThat(e.code()).isEqualTo(code);
        });
    }

    // ---- happy paths ----

    @Test
    void validLimitOrderIsConvertedToTicksAndLots() {
        ValidatedOrder v = validator.validate(limit("65000.25", "0.5"));

        assertThat(v.priceTicks()).isEqualTo(6_500_025);
        assertThat(v.quantityLots()).isEqualTo(5_000);
        assertThat(v.timeInForce()).isEqualTo(TimeInForce.GTC); // default for LIMIT
        assertThat(v.symbol()).isEqualTo("BTC-USD");
    }

    @Test
    void validMarketOrderDefaultsToIoc() {
        ValidatedOrder v = validator.validate(market("1", null));

        assertThat(v.priceTicks()).isZero();
        assertThat(v.timeInForce()).isEqualTo(TimeInForce.IOC);
    }

    @Test
    void marketFokIsAllowed() {
        assertThat(validator.validate(market("1", TimeInForce.FOK)).timeInForce()).isEqualTo(TimeInForce.FOK);
    }

    @Test
    void validatedOrderBuildsEngineOrder() {
        Order limit = validator.validate(limit("100.00", "2")).toOrder(7, 123);
        Order market = validator.validate(market("1", null)).toOrder(8, 124);

        assertThat(limit.orderId()).isEqualTo(7);
        assertThat(limit.price()).isEqualTo(10_000);
        assertThat(limit.quantity()).isEqualTo(20_000);
        assertThat(limit.accountId()).isEqualTo("alice");
        assertThat(market.isMarket()).isTrue();
        assertThat(market.timeInForce()).isEqualTo(TimeInForce.IOC);
    }

    // ---- individual rules ----

    @Test
    void rejectsUnknownSymbol() {
        var req = new OrderRequest("alice", "DOGE-USD", Side.BUY, OrderType.LIMIT, null, bd("1"), bd("1"));
        assertSingleError(req, "symbol", ErrorCode.UNKNOWN_SYMBOL);
    }

    @Test
    void rejectsHaltedSymbol() {
        instruments.halt("BTC-USD");
        assertSingleError(limit("100", "1"), "symbol", ErrorCode.INSTRUMENT_HALTED);
    }

    @Test
    void rejectsPriceNotOnTickGrid() {
        assertSingleError(limit("65000.255", "1"), "price", ErrorCode.INVALID_TICK_SIZE);
    }

    @Test
    void rejectsQuantityNotOnLotGrid() {
        assertSingleError(limit("100", "0.00015"), "quantity", ErrorCode.INVALID_LOT_SIZE);
    }

    @Test
    void rejectsNonPositiveQuantityAndPrice() {
        assertSingleError(limit("100", "0"), "quantity", ErrorCode.INVALID_QUANTITY);
        assertSingleError(limit("100", "-1"), "quantity", ErrorCode.INVALID_QUANTITY);
        assertSingleError(limit("0", "1"), "price", ErrorCode.INVALID_PRICE);
        assertSingleError(limit("-5", "1"), "price", ErrorCode.INVALID_PRICE);
    }

    @Test
    void limitRequiresPrice() {
        assertSingleError(limit(null, "1"), "price", ErrorCode.REQUIRED);
    }

    @Test
    void marketMustNotHavePrice() {
        var req = new OrderRequest("alice", "BTC-USD", Side.BUY, OrderType.MARKET, null, bd("100"), bd("1"));
        assertSingleError(req, "price", ErrorCode.PRICE_NOT_ALLOWED);
    }

    @Test
    void marketCannotBeGtc() {
        assertSingleError(market("1", TimeInForce.GTC), "timeInForce", ErrorCode.INVALID_TIME_IN_FORCE);
    }

    @Test
    void rejectsValuesTooLargeForEngine() {
        assertSingleError(limit("1e30", "1"), "price", ErrorCode.VALUE_OUT_OF_RANGE);
        assertSingleError(limit("1", "1e30"), "quantity", ErrorCode.VALUE_OUT_OF_RANGE);
    }

    @Test
    void reportsAllMissingFieldsAtOnce() {
        var req = new OrderRequest(" ", null, null, null, null, null, null);

        assertThat(errorsFor(req))
                .extracting(ValidationError::field, ValidationError::code)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("accountId", ErrorCode.REQUIRED),
                        org.assertj.core.groups.Tuple.tuple("symbol", ErrorCode.REQUIRED),
                        org.assertj.core.groups.Tuple.tuple("side", ErrorCode.REQUIRED),
                        org.assertj.core.groups.Tuple.tuple("type", ErrorCode.REQUIRED),
                        org.assertj.core.groups.Tuple.tuple("quantity", ErrorCode.REQUIRED));
    }

    @Test
    void reportsMultipleRuleViolationsTogether() {
        assertThat(errorsFor(limit("65000.255", "0.00015")))
                .extracting(ValidationError::code)
                .containsExactlyInAnyOrder(ErrorCode.INVALID_TICK_SIZE, ErrorCode.INVALID_LOT_SIZE);
    }
}
