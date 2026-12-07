package com.ome.validation;

import com.ome.domain.Instrument;
import com.ome.domain.InstrumentRegistry;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.TimeInForce;
import com.ome.exception.ErrorCode;
import com.ome.exception.OrderRejectedException;
import com.ome.exception.ValidationError;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Structural validation of an {@link OrderRequest} and conversion to engine units.
 * Collects <b>all</b> errors before rejecting. Stateless and thread-safe.
 *
 * <p>Rules:
 * <ul>
 *   <li>accountId, symbol, side, type, quantity are required</li>
 *   <li>symbol must be known and not halted</li>
 *   <li>quantity &gt; 0 and a whole number of lots</li>
 *   <li>LIMIT: price required, &gt; 0, a whole number of ticks</li>
 *   <li>MARKET: price must be absent; time in force must be IOC or FOK (a market order never rests)</li>
 * </ul>
 */
public class OrderValidator {

    private final InstrumentRegistry instruments;

    public OrderValidator(InstrumentRegistry instruments) {
        this.instruments = Objects.requireNonNull(instruments, "instruments");
    }

    /** @throws OrderRejectedException with stage VALIDATION listing every problem found */
    public ValidatedOrder validate(OrderRequest req) {
        Objects.requireNonNull(req, "request");
        List<ValidationError> errors = new ArrayList<>();

        if (req.accountId() == null || req.accountId().isBlank()) {
            errors.add(required("accountId"));
        }
        if (req.side() == null) {
            errors.add(required("side"));
        }
        if (req.type() == null) {
            errors.add(required("type"));
        }

        Instrument instrument = checkInstrument(req.symbol(), errors);
        TimeInForce tif = checkTimeInForce(req, errors);
        long lots = checkQuantity(req.quantity(), instrument, errors);
        long ticks = checkPrice(req, instrument, errors);

        if (!errors.isEmpty()) {
            throw new OrderRejectedException(OrderRejectedException.Stage.VALIDATION, errors);
        }
        return new ValidatedOrder(instrument, req.accountId(), req.side(), req.type(), tif, ticks, lots);
    }

    private Instrument checkInstrument(String symbol, List<ValidationError> errors) {
        if (symbol == null || symbol.isBlank()) {
            errors.add(required("symbol"));
            return null;
        }
        Instrument instrument = instruments.find(symbol).orElse(null);
        if (instrument == null) {
            errors.add(new ValidationError("symbol", ErrorCode.UNKNOWN_SYMBOL, "Unknown symbol " + symbol));
        } else if (!instruments.isActive(symbol)) {
            errors.add(new ValidationError("symbol", ErrorCode.INSTRUMENT_HALTED, "Trading in " + symbol + " is halted"));
        }
        return instrument;
    }

    private static TimeInForce checkTimeInForce(OrderRequest req, List<ValidationError> errors) {
        if (req.type() == OrderType.MARKET) {
            if (req.timeInForce() == TimeInForce.GTC) {
                errors.add(new ValidationError("timeInForce", ErrorCode.INVALID_TIME_IN_FORCE,
                        "MARKET orders cannot rest on the book; use IOC or FOK"));
            }
            return req.timeInForce() == null ? TimeInForce.IOC : req.timeInForce();
        }
        return req.timeInForce() == null ? TimeInForce.GTC : req.timeInForce();
    }

    private static long checkQuantity(BigDecimal qty, Instrument instrument, List<ValidationError> errors) {
        if (qty == null) {
            errors.add(required("quantity"));
            return 0;
        }
        if (qty.signum() <= 0) {
            errors.add(new ValidationError("quantity", ErrorCode.INVALID_QUANTITY, "Quantity must be greater than 0"));
            return 0;
        }
        if (instrument == null) {
            return 0; // can't check lot size without the instrument; symbol error already reported
        }
        if (!instrument.isLotAligned(qty)) {
            errors.add(new ValidationError("quantity", ErrorCode.INVALID_LOT_SIZE,
                    "Quantity must be a multiple of " + instrument.lotSize().toPlainString()));
            return 0;
        }
        try {
            return instrument.toLots(qty);
        } catch (ArithmeticException e) {
            errors.add(new ValidationError("quantity", ErrorCode.VALUE_OUT_OF_RANGE, "Quantity is too large"));
            return 0;
        }
    }

    private static long checkPrice(OrderRequest req, Instrument instrument, List<ValidationError> errors) {
        BigDecimal price = req.price();
        if (req.type() == OrderType.MARKET) {
            if (price != null) {
                errors.add(new ValidationError("price", ErrorCode.PRICE_NOT_ALLOWED, "MARKET orders must not have a price"));
            }
            return 0;
        }
        if (req.type() == null) {
            return 0; // type error already reported
        }
        if (price == null) {
            errors.add(required("price"));
            return 0;
        }
        if (price.signum() <= 0) {
            errors.add(new ValidationError("price", ErrorCode.INVALID_PRICE, "Price must be greater than 0"));
            return 0;
        }
        if (instrument == null) {
            return 0;
        }
        if (!instrument.isTickAligned(price)) {
            errors.add(new ValidationError("price", ErrorCode.INVALID_TICK_SIZE,
                    "Price must be a multiple of " + instrument.tickSize().toPlainString()));
            return 0;
        }
        try {
            return instrument.toTicks(price);
        } catch (ArithmeticException e) {
            errors.add(new ValidationError("price", ErrorCode.VALUE_OUT_OF_RANGE, "Price is too large"));
            return 0;
        }
    }

    private static ValidationError required(String field) {
        return new ValidationError(field, ErrorCode.REQUIRED, field + " is required");
    }
}
