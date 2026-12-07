package com.ome.engine.model;

public enum CancelReason {
    /** Cancelled at the user's request. */
    USER_REQUESTED,
    /** IOC or MARKET order: the part that could not be filled immediately. */
    UNFILLED_REMAINDER,
    /** FOK order: the full quantity was not available, so nothing traded. */
    FOK_NOT_FILLABLE
}
