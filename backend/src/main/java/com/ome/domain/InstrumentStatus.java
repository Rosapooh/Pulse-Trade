package com.ome.domain;

public enum InstrumentStatus {
    /** Accepting new orders. */
    ACTIVE,
    /** New orders rejected; cancels still allowed. */
    HALTED
}
