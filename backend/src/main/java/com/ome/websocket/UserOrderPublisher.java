package com.ome.websocket;

import com.ome.api.mapper.DtoMapper;
import com.ome.engine.MatchResult;
import com.ome.sequencer.EngineListener;
import com.ome.sequencer.OrderCommand;
import com.ome.store.AffectedOrders;
import com.ome.store.OrderStore;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

/**
 * Sends each affected order's latest state to its owner at {@code /user/queue/orders}.
 * One message per order per command (not per event), so a taker sweeping 3 levels gets one
 * update with its final state, and each maker gets one update.
 *
 * <p>Must run after {@link OrderStore} so it reads the updated views.
 */
public class UserOrderPublisher implements EngineListener {

    public static final String ORDERS_QUEUE = "/queue/orders";

    private final SimpMessageSendingOperations messaging;
    private final OrderStore orderStore;
    private final DtoMapper mapper;

    public UserOrderPublisher(SimpMessageSendingOperations messaging, OrderStore orderStore, DtoMapper mapper) {
        this.messaging = messaging;
        this.orderStore = orderStore;
        this.mapper = mapper;
    }

    @Override
    public void onProcessed(OrderCommand command, MatchResult result) {
        for (long orderId : AffectedOrders.of(result)) {
            orderStore.find(orderId).ifPresent(view ->
                    messaging.convertAndSendToUser(view.accountId(), ORDERS_QUEUE, mapper.toResponse(view)));
        }
    }
}
