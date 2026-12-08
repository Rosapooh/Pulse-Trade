package com.ome.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimiterTest {

    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-07T10:00:00Z");

        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final MutableClock clock = new MutableClock();
    private final RateLimiter limiter = new RateLimiter(2, Duration.ofMinutes(10), clock);

    @Test
    void allowsUpToTheLimitPerKeyWithinTheWindowThenRecovers() {
        assertThat(limiter.tryAcquire("a")).isTrue();
        assertThat(limiter.tryAcquire("a")).isTrue();
        assertThat(limiter.tryAcquire("a")).isFalse();
        assertThat(limiter.tryAcquire("b")).isTrue();            // keys are independent

        clock.now = clock.now.plus(Duration.ofMinutes(10));      // the first two age out
        assertThat(limiter.allowed("a")).isTrue();
        assertThat(limiter.tryAcquire("a")).isTrue();
    }

    @Test
    void recordCountsWithoutChecking() {
        limiter.record("x");
        limiter.record("x");
        assertThat(limiter.allowed("x")).isFalse();
    }

    @Test
    void clientIpIsTheLastForwardedHopOrTheRemoteAddress() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("192.168.1.9");
        assertThat(ClientIp.of(request)).isEqualTo("192.168.1.9");
        request.addHeader("X-Forwarded-For", "6.6.6.6, 203.0.113.7 ");
        assertThat(ClientIp.of(request)).isEqualTo("203.0.113.7");
    }
}
