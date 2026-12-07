package com.ome.api.dto;

import java.math.BigDecimal;

/** One aggregated price level. In a book delta, quantity 0 means the level was removed. */
public record PriceLevelResponse(BigDecimal price, BigDecimal quantity, int orderCount) {
}
