package com.ome.exception;

/** Machine-readable reasons an order request is refused. Stable: clients may switch on these. */
public enum ErrorCode {
    // validation
    REQUIRED,
    UNKNOWN_SYMBOL,
    INSTRUMENT_HALTED,
    INVALID_QUANTITY,
    INVALID_LOT_SIZE,
    INVALID_PRICE,
    INVALID_TICK_SIZE,
    PRICE_NOT_ALLOWED,
    INVALID_TIME_IN_FORCE,
    VALUE_OUT_OF_RANGE,
    /** Request body is not valid JSON, has a wrong type, or fails a bean-validation constraint. */
    INVALID_FORMAT,

    // risk
    MAX_QUANTITY_EXCEEDED,
    MAX_NOTIONAL_EXCEEDED,
    PRICE_OUTSIDE_BAND,
    /** Not enough available funds (balance minus what open orders already hold). */
    INSUFFICIENT_BALANCE,
    // deposits
    /** The asset is not traded here (only USD and the coins of listed markets). */
    UNKNOWN_ASSET,
    /** A single deposit is worth more than the configured maximum. */
    MAX_DEPOSIT_EXCEEDED
}
