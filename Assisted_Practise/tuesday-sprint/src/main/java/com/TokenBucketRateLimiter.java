package com.sprint;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe, per-user Token Bucket Rate Limiter engineered for deterministic testing.
 */
public class TokenBucketRateLimiter {

    private final long maxCapacity;
    private final double refillTokensPerMillis;

    /* =========================================================================
     * 🚫 ARCHITECTURAL TRAP AVOIDED: NEVER CALL Instant.now() OR System.nanoTime() DIRECTLY!
     * =========================================================================
     * Why hardcoding static system clocks is a fatal mistake in production & interviews:
     *   1. Test Flakiness: Tests relying on wall-clock time pass on a fast developer laptop
     *      but fail randomly on a CPU-throttled CI runner when a GC pause shifts `now()` by 15ms.
     *   2. Slow Suites: Testing a "60-second refill window" forces you to call `Thread.sleep(60_000)`,
     *      making test suites painfully slow.
     *   3. Unreachable Edge Cases: You cannot simulate a 100-year clock jump (`Long.MAX_VALUE`)
     *      to prove your math doesn't suffer from integer overflow without mocking the clock.
     *
     * FIX: Inject `java.time.Clock` via constructor (Dependency Inversion).
     *   - Production passes `Clock.systemUTC()`.
     *   - Unit tests pass a mutable `FakeClock` that jumps time forward in O(1) nanoseconds!
     */
    private final Clock clock;

    // Lock-free per-user state stored atomically inside a ConcurrentHashMap
    private final ConcurrentHashMap<String, AtomicReference<BucketState>> userBuckets = new ConcurrentHashMap<>();

    // Immutable snapshot of a user's bucket at a specific timestamp
    private record BucketState(double availableTokens, long lastRefillMillis) {}

    /**
     * @param maxCapacity          Maximum burst tokens a user can accumulate (must be > 0).
     * @param refillTokensPerSec   Smooth refill rate in tokens per second (must be > 0 and finite).
     * @param clock                Injected time source (Clock.systemUTC() in prod, FakeClock in tests).
     */
    public TokenBucketRateLimiter(long maxCapacity, double refillTokensPerSec, Clock clock) {
        if (maxCapacity <= 0) {
            throw new IllegalArgumentException("maxCapacity must be strictly positive (> 0), got: " + maxCapacity);
        }
        if (refillTokensPerSec <= 0 || Double.isNaN(refillTokensPerSec) || Double.isInfinite(refillTokensPerSec)) {
            throw new IllegalArgumentException("refillTokensPerSec must be a positive finite number, got: " + refillTokensPerSec);
        }
        if (clock == null) {
            throw new IllegalArgumentException("Clock must not be null");
        }

        this.maxCapacity = maxCapacity;
        this.refillTokensPerMillis = refillTokensPerSec / 1_000.0;
        this.clock = clock;
    }

    /**
     * Attempts to consume 1 token for the given userId.
     *
     * @return true if allowed; false if rate-limited.
     */
    public boolean tryAcquire(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId must not be null or blank");
        }

        long nowMillis = clock.millis();

        // Lazily initialize a full bucket for first-time users
        AtomicReference<BucketState> stateRef = userBuckets.computeIfAbsent(
            userId,
            id -> new AtomicReference<>(new BucketState(maxCapacity, nowMillis))
        );

        // Lock-free Compare-And-Swap (CAS) loop ensures thread safety under heavy concurrency
        // without blocking virtual threads or carrier threads.
        while (true) {
            BucketState current = stateRef.get();

            // Guard against backwards clock drift (e.g., NTP adjustments)
            long elapsedMillis = Math.max(0L, nowMillis - current.lastRefillMillis());

            // OVERFLOW PROTECTION:
            // Multiplying a massive elapsedMillis (e.g., 50 years) by refillTokensPerMillis
            // in `double` avoids `long` arithmetic wrap-around to negative numbers, and
            // `Math.min(maxCapacity, ...)` clamps the result safely to maxCapacity!
            double tokensToAdd = elapsedMillis * refillTokensPerMillis;
            double refilledTokens = Math.min((double) maxCapacity, current.availableTokens() + tokensToAdd);

            if (refilledTokens < 1.0) {
                // Not enough tokens even after smooth refill -> reject request
                return false;
            }

            // Consume 1 token and advance the refill timestamp
            BucketState updated = new BucketState(refilledTokens - 1.0, nowMillis);
            if (stateRef.compareAndSet(current, updated)) {
                return true;
            }
            // If another thread updated stateRef concurrently, loop and retry with fresh state
        }
    }
}
/**
 * Frontier AI models often try to "cheat"coding benchmarks by writing brittle
 * if(input==X) return Y shortcuts,relying on wall-clock timing,or exploiting unisolated state.
 * Your job is to write deterministic verifiers(binary fail/pass)that catch every shortcut while
 * accepting any clean,valid architecture.
 */
