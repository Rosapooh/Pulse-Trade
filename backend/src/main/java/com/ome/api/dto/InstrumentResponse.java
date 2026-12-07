package com.ome.api.dto;

import com.ome.domain.InstrumentStatus;

import java.math.BigDecimal;

public record InstrumentResponse(
        String symbol,
        BigDecimal tickSize,
        BigDecimal lotSize,
        InstrumentStatus status,
        BigDecimal maxOrderQuantity,
        BigDecimal maxOrderNotional,
        BigDecimal priceBandPercent
) {
}
