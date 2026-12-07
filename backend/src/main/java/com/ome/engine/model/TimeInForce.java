package com.ome.engine.model;

public enum TimeInForce {
    /** Good-til-cancelled: an unfilled LIMIT remainder rests on the book. */
    GTC,
    /** Immediate-or-cancel: fill what is possible now, cancel the rest. */
    IOC,
    /** Fill-or-kill: fill the entire quantity immediately or cancel without trading. */
    FOK
}
