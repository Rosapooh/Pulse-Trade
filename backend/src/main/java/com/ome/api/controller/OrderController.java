package com.ome.api.controller;

import com.ome.api.dto.OrderResponse;
import com.ome.api.dto.PlaceOrderRequest;
import com.ome.api.dto.PlaceOrderResponse;
import com.ome.service.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.List;

/** The authenticated user's orders. The account is always taken from the JWT subject. */
@RestController
@RequestMapping("/api/orders")
public class OrderController {

    public enum StatusFilter { OPEN, ALL }

    private final OrderService orders;

    public OrderController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping
    public ResponseEntity<PlaceOrderResponse> place(@AuthenticationPrincipal Jwt user,
                                                    @Valid @RequestBody PlaceOrderRequest request) {
        PlaceOrderResponse response = orders.placeOrder(user.getSubject(), request);
        return ResponseEntity
                .created(ServletUriComponentsBuilder.fromCurrentRequest()
                        .path("/{id}").buildAndExpand(response.order().orderId()).toUri())
                .body(response);
    }

    @GetMapping
    public List<OrderResponse> list(@AuthenticationPrincipal Jwt user,
                                    @RequestParam(defaultValue = "OPEN") StatusFilter status,
                                    @RequestParam(required = false) String symbol,
                                    @RequestParam(defaultValue = "100") @Min(1) @Max(500) int limit) {
        return orders.listOrders(user.getSubject(), status == StatusFilter.OPEN, symbol, limit);
    }

    @GetMapping("/{orderId}")
    public OrderResponse get(@AuthenticationPrincipal Jwt user, @PathVariable long orderId) {
        return orders.getOrder(user.getSubject(), orderId);
    }

    @DeleteMapping("/{orderId}")
    public OrderResponse cancel(@AuthenticationPrincipal Jwt user, @PathVariable long orderId) {
        return orders.cancelOrder(user.getSubject(), orderId);
    }
}
