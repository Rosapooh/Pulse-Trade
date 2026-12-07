package com.ome.api.dto;

import java.util.List;

/** Result of placing an order: its state after matching, plus the trades it caused. */
public record PlaceOrderResponse(OrderResponse order, List<TradeResponse> trades) {
}
