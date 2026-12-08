package com.ome.security;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Sliding-window limiter: at most {@code limit} events per key within {@code window}. In memory,
 * which suits the single-instance engine. Keys with no recent events are dropped as they age out.
 */
public class RateLimiter {

    private final int limit;
    private final Duration window;
    private final Clock clock;
    private final Map<String, Deque<Long>> events = new HashMap<>();

    public RateLimiter(int limit, Duration window, Clock clock) {
        this.limit = limit;
        this.window = window;
        this.clock = clock;
    }

    /** Records an event for the key if it is under the limit. @return false if over the limit */
    public synchronized boolean tryAcquire(String key) {
        if (!allowed(key)) {
            return false;
        }
        events.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(clock.millis());
        return true;
    }

    /** True if one more event for the key would be within the limit (records nothing). */
    public synchronized boolean allowed(String key) {
        long cutoff = clock.millis() - window.toMillis();
        for (Iterator<Map.Entry<String, Deque<Long>>> it = events.entrySet().iterator(); it.hasNext(); ) {
            Deque<Long> times = it.next().getValue();
            while (!times.isEmpty() && times.peekFirst() <= cutoff) {
                times.removeFirst();
            }
            if (times.isEmpty()) {
                it.remove();
            }
        }
        Deque<Long> times = events.get(key);
        return times == null || times.size() < limit;
    }

    /** Records an event without checking (e.g. a failed login). */
    public synchronized void record(String key) {
        events.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(clock.millis());
    }
}
