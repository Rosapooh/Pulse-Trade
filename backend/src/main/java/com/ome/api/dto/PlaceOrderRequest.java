package com.ome.api.dto;

import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/**
 * POST /api/orders body. Prices/quantities may be sent as JSON strings ("65000.25") or numbers;
 * strings are recommended to avoid floating-point loss in JavaScript clients.
 * Only shape is checked here; trading rules are enforced by {@code OrderValidator}.
 */
public record PlaceOrderRequest(
        @NotBlank String symbol,
        @NotNull Side side,
        @NotNull OrderType type,
        TimeInForce timeInForce,
        BigDecimal price,
        @NotNull BigDecimal quantity
) {
}
