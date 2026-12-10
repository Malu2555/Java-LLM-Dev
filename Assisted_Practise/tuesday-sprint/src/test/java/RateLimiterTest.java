
package com.sprint;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Deterministic JUnit 5 Verification Suite for TokenBucketRateLimiter.
 * Executes 60+ seconds of simulated traffic in < 5ms with ZERO Thread.sleep() calls.
 */
class RateLimiterTest {

    private FakeClock fakeClock;

    @BeforeEach
    void setUp() {
        // Anchor all tests at a clean, deterministic epoch timestamp
        fakeClock = new FakeClock(Instant.parse("2026-01-01T00:00:00Z"));
    }

    @Test
    @DisplayName("Simulates 60s of burst exhaustion, smooth refill, and capacity clamping in < 5ms")
    void simulatesSixtySecondsOfTrafficDeterministically() {
        // Bucket allows burst of 10 requests and refills smoothly at 2 tokens/second (1 token per 500ms)
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(10, 2.0, fakeClock);
        String user = "user-alpha";

        // 1. BURST EXHAUSTION AT t=0s: Consume all 10 initial tokens immediately
        for (int i = 0; i < 10; i++) {
            assertThat(limiter.tryAcquire(user))
                .as("Burst request #%d at t=0ms should succeed", i + 1)
                .isTrue();
        }
        // 11th immediate request at t=0s must be rejected
        assertThat(limiter.tryAcquire(user)).isFalse();

        // 2. SUB-TOKEN SMOOTH REFILL AT t=250ms:
        // At 2 tokens/sec, 250ms generates 0.5 tokens—still < 1.0, so request must fail!
        fakeClock.advance(Duration.ofMillis(250));
        assertThat(limiter.tryAcquire(user))
            .as("0.5 tokens refilled after 250ms is insufficient for 1 request")
            .isFalse();

        // 3. EXACT TOKEN THRESHOLD AT t=500ms:
        // Advancing another 250ms reaches 500ms total = 1.0 full token available!
        fakeClock.advance(Duration.ofMillis(250));
        assertThat(limiter.tryAcquire(user))
            .as("1.0 full token should be available at exactly t=500ms")
            .isTrue();
        assertThat(limiter.tryAcquire(user)).isFalse();

        // 4. SIMULATE 60 SECONDS OF IDLE TIME (t=60.5s):
        // 60s * 2 tokens/sec = 120 tokens generated, MUST clamp at maxCapacity (10), never 120!
        fakeClock.advance(Duration.ofSeconds(60));

        for (int i = 0; i < 10; i++) {
            assertThat(limiter.tryAcquire(user))
                .as("Clamped burst request #%d after 60s idle should succeed", i + 1)
                .isTrue();
        }
        assertThat(limiter.tryAcquire(user))
            .as("11th request after 60s idle must fail because bucket capped at capacity=10")
            .isFalse();
    }

    @Test
    @DisplayName("Isolates rate limits cleanly across different userIds")
    void enforcesPerUserIsolation() {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(1, 1.0, fakeClock);

        assertThat(limiter.tryAcquire("user-1")).isTrue();
        assertThat(limiter.tryAcquire("user-1")).isFalse(); // user-1 exhausted

        // user-2 has an independent bucket and must not be penalized by user-1's traffic
        assertThat(limiter.tryAcquire("user-2")).isTrue();
    }

    @ParameterizedTest(name = "Invalid capacity={0} throws IllegalArgumentException")
    @ValueSource(longs = {0L, -1L, -100L, Long.MIN_VALUE})
    @DisplayName("Boundary Test: Rejects zero and negative bucket capacities")
    void rejectsNonPositiveCapacity(long invalidCapacity) {
        assertThatThrownBy(() -> new TokenBucketRateLimiter(invalidCapacity, 5.0, fakeClock))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("maxCapacity");
    }

    @ParameterizedTest(name = "Invalid refillRate={0} throws IllegalArgumentException")
    @ValueSource(doubles = {0.0, -0.001, -50.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    @DisplayName("Boundary Test: Rejects zero, negative, NaN, and infinite refill rates")
    void rejectsInvalidRefillRates(double invalidRate) {
        assertThatThrownBy(() -> new TokenBucketRateLimiter(10, invalidRate, fakeClock))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("refillTokensPerSec");
    }

    @ParameterizedTest(name = "Elapsed jump of {0} ms safely clamps to capacity={1} without integer overflow")
    @CsvSource({
        "60000, 10",                  // 1 minute
        "31536000000, 10",            // 1 year in milliseconds
        "3153600000000000, 10",       // 100,000 years in milliseconds
        "4611686018427387903, 10"     // Long.MAX_VALUE / 2 (tests extreme elapsed time math)
    })
    @DisplayName("Boundary Test: Massive elapsed time jumps never overflow into negative tokens")
    void handlesMassiveTimeJumpsWithoutIntegerOverflow(long elapsedMillisJump, long capacity) {
        // High refill rate (10,000 tokens/sec) combined with multi-millennia time jump
        // would overflow a naive `long elapsed * rate` calculation into a negative number!
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(capacity, 10_000.0, fakeClock);

        // Drain the bucket completely at t=0
        for (int i = 0; i < capacity; i++) {
            assertThat(limiter.tryAcquire("overflow-user")).isTrue();
        }
        assertThat(limiter.tryAcquire("overflow-user")).isFalse();

        // Jump the clock forward by a massive duration
        fakeClock.advance(Duration.ofMillis(elapsedMillisJump));

        // Verify bucket recovered cleanly up to `capacity` and did NOT overflow negative
        for (int i = 0; i < capacity; i++) {
            assertThat(limiter.tryAcquire("overflow-user"))
                .as("Request #%d after %d ms jump should succeed", i + 1, elapsedMillisJump)
                .isTrue();
        }
        assertThat(limiter.tryAcquire("overflow-user")).isFalse();
    }

    @Test
    @DisplayName("Boundary Test: Backwards NTP clock drift never corrupts token count")
    void handlesBackwardsClockDriftSafely() {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(5, 1.0, fakeClock);

        // Drain 1 token (4 remaining)
        assertThat(limiter.tryAcquire("ntp-user")).isTrue();

        // Simulate OS NTP daemon stepping system clock backwards by 10 seconds
        fakeClock.advance(Duration.ofSeconds(-10));

        // Should still have 4 tokens left (not negative tokens from negative elapsed time!)
        for (int i = 0; i < 4; i++) {
            assertThat(limiter.tryAcquire("ntp-user")).isTrue();
        }
        assertThat(limiter.tryAcquire("ntp-user")).isFalse();
    }

    /**
     * Mutable, thread-safe FakeClock implementation of java.time.Clock.
     * Allows deterministic time travel in O(1) without external mocking libraries.
     */
    static final class FakeClock extends Clock {
        private final AtomicLong currentEpochMillis;
        private final ZoneId zone;

        FakeClock(Instant initialInstant) {
            this(initialInstant, ZoneOffset.UTC);
        }

        FakeClock(Instant initialInstant, ZoneId zone) {
            this.currentEpochMillis = new AtomicLong(initialInstant.toEpochMilli());
            this.zone = zone;
        }

        /** Advances (or rewinds) simulated time instantaneously. */
        void advance(Duration duration) {
            currentEpochMillis.addAndGet(duration.toMillis());
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new FakeClock(instant(), zone);
        }

        @Override
        public long millis() {
            return currentEpochMillis.get();
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(currentEpochMillis.get());
        }
    }
}
