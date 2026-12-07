package com.ome.engine.event;

/**
 * Immutable output of the matching engine. Every state change is described by an event,
 * so downstream consumers (WebSocket, persistence, journal) never touch engine internals.
 */
public sealed interface EngineEvent
        permits OrderAcceptedEvent, OrderRejectedEvent, OrderFilledEvent, OrderCancelledEvent,
                CancelRejectedEvent, TradeExecutedEvent, BookUpdatedEvent {

    String symbol();

    long timestamp();
}
