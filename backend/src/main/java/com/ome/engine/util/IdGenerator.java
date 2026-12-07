package com.ome.engine.util;

import java.util.concurrent.atomic.AtomicLong;

/** Monotonic, thread-safe id source for orders and trades. */
public final class IdGenerator {

    private final AtomicLong last;

    public IdGenerator() {
        this(0L);
    }

    /** @param lastIssued the last id already used (e.g. restored after recovery); next id is lastIssued + 1 */
    public IdGenerator(long lastIssued) {
        this.last = new AtomicLong(lastIssued);
    }

    public long next() {
        return last.incrementAndGet();
    }

    public long current() {
        return last.get();
    }

    /** Ensures the next id is greater than {@code lastIssued} (used after recovery). Never moves backwards. */
    public void advanceTo(long lastIssued) {
        last.accumulateAndGet(lastIssued, Math::max);
    }
}
