package com.ome.validation;

import com.ome.domain.Instrument;
import com.ome.domain.RiskLimits;
import com.ome.exception.ErrorCode;
import com.ome.exception.OrderRejectedException;
import com.ome.exception.ValidationError;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.List;

/**
 * Pre-trade risk checks ("fat-finger" protection). Stateless and thread-safe.
 *
 * <ul>
 *   <li><b>Max quantity:</b> order quantity ≤ {@code maxOrderQuantity}.</li>
 *   <li><b>Max notional:</b> price × quantity ≤ {@code maxOrderNotional}. MARKET orders are
 *       valued at the reference price; without a reference, this check is skipped.</li>
 *   <li><b>Price band:</b> a LIMIT price must be within ±{@code priceBandPercent}% of the reference
 *       price (the real-world index price, see OrderService). Skipped without a reference.</li>
 * </ul>
 *
 * <p>The reference price is read just before submission, so it may move slightly before the
 * order is matched. That is acceptable for fat-finger protection, which uses wide bands.
 */
public class RiskChecker {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /**
     * @param referencePriceTicks reference (index) price in ticks, or {@code null} if there is none
     * @throws OrderRejectedException with stage RISK listing every breached limit
     */
    public void check(ValidatedOrder order, Long referencePriceTicks) {
        Instrument instrument = order.instrument();
        RiskLimits limits = instrument.riskLimits();
        List<ValidationError> errors = new ArrayList<>();

        BigDecimal quantity = instrument.fromLots(order.quantityLots());
        BigDecimal reference = referencePriceTicks == null ? null : instrument.fromTicks(referencePriceTicks);
        BigDecimal price = order.isMarket() ? reference : instrument.fromTicks(order.priceTicks());

        if (limits.maxOrderQuantity() != null && quantity.compareTo(limits.maxOrderQuantity()) > 0) {
            errors.add(new ValidationError("quantity", ErrorCode.MAX_QUANTITY_EXCEEDED,
                    "Quantity " + quantity.toPlainString() + " exceeds the maximum of "
                            + limits.maxOrderQuantity().toPlainString()));
        }

        if (limits.maxOrderNotional() != null && price != null) {
            BigDecimal notional = price.multiply(quantity);
            if (notional.compareTo(limits.maxOrderNotional()) > 0) {
                errors.add(new ValidationError("quantity", ErrorCode.MAX_NOTIONAL_EXCEEDED,
                        "Order value " + notional.stripTrailingZeros().toPlainString() + " exceeds the maximum of "
                                + limits.maxOrderNotional().toPlainString()));
            }
        }

        if (limits.priceBandPercent() != null && reference != null && !order.isMarket()) {
            BigDecimal band = reference.multiply(limits.priceBandPercent()).divide(HUNDRED, MathContext.DECIMAL64);
            BigDecimal low = reference.subtract(band);
            BigDecimal high = reference.add(band);
            if (price.compareTo(low) < 0 || price.compareTo(high) > 0) {
                errors.add(new ValidationError("price", ErrorCode.PRICE_OUTSIDE_BAND,
                        "Price " + price.toPlainString() + " is more than "
                                + limits.priceBandPercent().toPlainString() + "% away from the reference price "
                                + reference.toPlainString()));
            }
        }

        if (!errors.isEmpty()) {
            throw new OrderRejectedException(OrderRejectedException.Stage.RISK, errors);
        }
    }
}
