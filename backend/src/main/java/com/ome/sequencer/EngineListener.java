package com.ome.sequencer;

import com.ome.engine.MatchResult;

/**
 * Receives every processed command and its result, <b>on the engine thread</b>, in exactly
 * the order the engine applied them. Used by market data publishers (Phase 5) and the
 * persistence journal (Phase 6).
 *
 * <p>Implementations must be fast and must not block: hand slow work (DB writes, network)
 * off to another thread. An exception thrown here is logged and does not stop the engine.
 */
@FunctionalInterface
public interface EngineListener {

    void onProcessed(OrderCommand command, MatchResult result);
}
