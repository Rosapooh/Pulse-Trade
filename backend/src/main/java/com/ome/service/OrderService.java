package com.ome.service;

import com.ome.api.dto.OrderResponse;
import com.ome.api.dto.PlaceOrderRequest;
import com.ome.api.dto.PlaceOrderResponse;
import com.ome.account.AccountLedger;
import com.ome.api.mapper.DtoMapper;
import com.ome.domain.Instrument;
import com.ome.engine.MatchResult;
import com.ome.engine.event.CancelRejectedEvent;
import com.ome.engine.event.OrderRejectedEvent;
import com.ome.engine.model.Order;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.Side;
import com.ome.engine.util.IdGenerator;
import com.ome.exception.ErrorCode;
import com.ome.exception.OrderNotCancellableException;
import com.ome.exception.OrderNotFoundException;
import com.ome.exception.OrderRejectedException;
import com.ome.exception.ValidationError;
import com.ome.marketdata.ReferencePriceService;
import com.ome.persistence.OrderRepository;
import com.ome.sequencer.SequencerManager;
import com.ome.store.OrderStore;
import com.ome.store.OrderView;
import com.ome.validation.OrderRequest;
import com.ome.validation.OrderValidator;
import com.ome.validation.RiskChecker;
import com.ome.validation.ValidatedOrder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Order entry use cases. The flow for a new order:
 * <pre>
 *   validate → reference price (index) → risk check → assign id → engine (via sequencer) → read model
 * </pre>
 * The account id always comes from the authenticated user, never from the request body.
 */
public class OrderService {

    private final OrderValidator validator;
    private final RiskChecker riskChecker;
    private final SequencerManager sequencers;
    private final OrderStore orderStore;
    private final OrderRepository orderRepository;
    private final IdGenerator orderIds;
    private final DtoMapper mapper;
    private final Clock clock;
    private final EngineCalls engine;
    private final ReferencePriceService referencePrices;
    private final AccountLedger ledger; // null = balances disabled

    public OrderService(OrderValidator validator, RiskChecker riskChecker, SequencerManager sequencers,
                        OrderStore orderStore, OrderRepository orderRepository, IdGenerator orderIds,
                        DtoMapper mapper, Clock clock, Duration engineTimeout, ReferencePriceService referencePrices,
                        AccountLedger ledger) {
        this.validator = validator;
        this.riskChecker = riskChecker;
        this.sequencers = sequencers;
        this.orderStore = orderStore;
        this.orderRepository = orderRepository;
        this.orderIds = orderIds;
        this.mapper = mapper;
        this.clock = clock;
        this.engine = new EngineCalls(engineTimeout);
        this.referencePrices = referencePrices;
        this.ledger = ledger;
    }

    public PlaceOrderResponse placeOrder(String accountId, PlaceOrderRequest req) {
        ValidatedOrder validated = validator.validate(new OrderRequest(accountId, req.symbol(), req.side(),
                req.type(), req.timeInForce(), req.price(), req.quantity()));

        Long reference = bandReference(validated);
        riskChecker.check(validated, reference);

        long reservation = reserveFunds(accountId, validated, reference);
        Order order = validated.toOrder(orderIds.next(), clock.millis());
        MatchResult result;
        try {
            result = engine.await(sequencers.placeOrder(order), validated.symbol());
        } finally {
            // The ledger (an engine listener) has already turned it into a hold on the resting
            // remainder, if any, so the reservation can go.
            if (ledger != null) {
                ledger.release(reservation);
            }
        }

        result.eventsOf(OrderRejectedEvent.class).stream().findFirst().ifPresent(rejected -> {
            // Should not happen after validation; kept as a safety net.
            throw new OrderRejectedException(OrderRejectedException.Stage.VALIDATION, List.of(
                    new ValidationError("order", ErrorCode.INVALID_FORMAT, "Rejected by engine: " + rejected.reason())));
        });

        // Built from this command's own events, NOT from the shared order store: by now the engine
        // may have processed other commands that filled this (resting) order further, and the
        // response must agree with the trades it returns. Later changes arrive via WebSocket/GET.
        OrderView view = OrderStore.stateAfter(result, order.orderId()).orElseThrow();
        return new PlaceOrderResponse(mapper.toResponse(view), mapper.toTradeResponses(result.trades()));
    }

    /**
     * Anchor for the price band and market-order valuation: the real-world reference price (live
     * feed, or configured fallback) when there is one, like an exchange's index price. Only
     * without any reference does it fall back to our own last trade. Anchoring to the last
     * trade alone let one off-market trade (e.g. BTC at $78) lock the band far from reality.
     */
    private Long bandReference(ValidatedOrder validated) {
        Instrument instrument = validated.instrument();
        return referencePrices.current(validated.symbol())
                .map(r -> instrument.toTicks(instrument.roundToTick(r.price(), RoundingMode.HALF_EVEN)))
                .orElseGet(() -> engine.await(sequencers.lastTradePrice(validated.symbol()), validated.symbol()));
    }

    /**
     * Checks and reserves what the order could spend: a SELL its quantity of the base asset; a
     * BUY price × quantity of the quote asset. A MARKET buy has no price, so it is valued at the
     * worst price the band allows (reference + band%).
     */
    private long reserveFunds(String accountId, ValidatedOrder v, Long referenceTicks) {
        if (ledger == null) {
            return 0;
        }
        Instrument instrument = v.instrument();
        String[] assets = v.symbol().split("-");
        BigDecimal quantity = instrument.fromLots(v.quantityLots());
        if (v.side() == Side.SELL) {
            return ledger.reserve(accountId, assets[0], quantity);
        }
        BigDecimal price;
        if (!v.isMarket()) {
            price = instrument.fromTicks(v.priceTicks());
        } else if (referenceTicks != null) {
            BigDecimal band = instrument.riskLimits().priceBandPercent() == null
                    ? BigDecimal.TEN : instrument.riskLimits().priceBandPercent();
            price = instrument.fromTicks(referenceTicks)
                    .multiply(BigDecimal.ONE.add(band.movePointLeft(2)));
        } else {
            throw new OrderRejectedException(OrderRejectedException.Stage.RISK, List.of(new ValidationError("type",
                    ErrorCode.INSUFFICIENT_BALANCE, "Cannot value a market buy without a reference price; use a limit order")));
        }
        return ledger.reserve(accountId, assets[1], price.multiply(quantity));
    }

    public OrderResponse cancelOrder(String accountId, long orderId) {
        OrderView view = ownedOrder(accountId, orderId);
        if (view.status().isTerminal()) {
            throw new OrderNotCancellableException(orderId, view.status());
        }
        MatchResult result = engine.await(sequencers.cancelOrder(view.symbol(), orderId), view.symbol());
        if (!result.eventsOf(CancelRejectedEvent.class).isEmpty()) {
            // Filled by another order between our check and the cancel reaching the engine.
            OrderStatus now = orderStore.find(orderId).map(OrderView::status).orElse(OrderStatus.FILLED);
            throw new OrderNotCancellableException(orderId, now);
        }
        return mapper.toResponse(orderStore.find(orderId).orElseThrow());
    }

    public OrderResponse getOrder(String accountId, long orderId) {
        return mapper.toResponse(ownedOrder(accountId, orderId));
    }

    /**
     * Open orders always live in memory (restored at startup). History ({@code openOnly=false})
     * merges the database with memory, preferring the in-memory view: it is never older, and
     * the database is written asynchronously so it may not have the newest orders yet.
     */
    public List<OrderResponse> listOrders(String accountId, boolean openOnly, String symbol, int limit) {
        List<OrderView> memory = orderStore.findByAccount(accountId, openOnly, symbol, limit);
        if (openOnly) {
            return memory.stream().map(mapper::toResponse).toList();
        }
        Map<Long, OrderView> merged = new HashMap<>();
        orderRepository.findByAccount(accountId, symbol, limit).forEach(v -> merged.put(v.orderId(), v));
        memory.forEach(v -> merged.put(v.orderId(), v));
        return merged.values().stream()
                .sorted(Comparator.comparingLong(OrderView::orderId).reversed())
                .limit(limit)
                .map(mapper::toResponse)
                .toList();
    }

    /** Memory first (current state), then the database (orders closed before the last restart). */
    private OrderView ownedOrder(String accountId, long orderId) {
        return orderStore.find(orderId)
                .or(() -> orderRepository.findById(orderId))
                .filter(v -> v.accountId().equals(accountId))
                .orElseThrow(() -> new OrderNotFoundException(orderId));
    }
}
