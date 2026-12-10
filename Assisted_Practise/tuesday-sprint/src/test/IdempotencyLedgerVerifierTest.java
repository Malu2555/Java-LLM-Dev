package com.sprint;

import net.jqwik.api.*;
import net.jqwik.api.constraints.AlphaChars;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;
import net.jqwik.api.constraints.StringLength;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * RL-Grade Deterministic Verifier for IdempotencyLedger.
 * Combines:
 *   1. CountDownLatch starting-gun barriers (maximizes race-condition collisions with zero Thread.sleep)
 *   2. jqwik Property-Based Fuzzing + Shrinking (tests hundreds of randomized key/thread sequences)
 */
class IdempotencyLedgerVerifierTest {

    // =========================================================================
    // PART A: DETERMINISTIC CONCURRENCY BARRIER TEST (JUnit 5 + CountDownLatch)
    // =========================================================================

    @Test
    @DisplayName("Barrier Test: 100 simultaneous threads on the same key execute the side effect EXACTLY ONCE")
    void provesExactlyOnceExecutionUnderMaximumContention() throws Exception {
        IdempotencyLedger<String> ledger = new IdempotencyLedger<>();
        AtomicInteger sideEffectExecutionCount = new AtomicInteger(0);

        int concurrentThreads = 100;

        // STARTING-GUN PATTERN (Replaces flaky Thread.sleep):
        // - `readyLatch`: Main thread waits until all 100 virtual threads are spawned and parked.
        // - `startGun`: Main thread fires once; all 100 threads hit `executeOnce()` simultaneously!
        CountDownLatch readyLatch = new CountDownLatch(concurrentThreads);
        CountDownLatch startGun = new CountDownLatch(1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> futures = new java.util.ArrayList<>();

            for (int i = 0; i < concurrentThreads; i++) {
                futures.add(executor.submit(() -> {
                    readyLatch.countDown(); // Signal: "I am ready at the starting line"
                    startGun.await();       // Park until the starting gun fires

                    return ledger.executeOnce("payment-tx-999", () -> {
                        int count = sideEffectExecutionCount.incrementAndGet();
                        return "RECEIPT-" + count;
                    });
                }));
            }

            // Wait deterministically for all 100 virtual threads to reach the barrier
            assertThat(readyLatch.await(5, TimeUnit.SECONDS)).isTrue();

            // Fire! All 100 threads collide on `putIfAbsent` at the exact same instant
            startGun.countDown();

            // Collect all 100 results
            Set<String> distinctResults = ConcurrentHashMap.newKeySet();
            for (Future<String> future : futures) {
                distinctResults.add(future.get(5, TimeUnit.SECONDS));
            }

            // INVARIANT 1: The payment action executed literally 1 time (never 2, never 100)
            assertThat(sideEffectExecutionCount.get()).isEqualTo(1);

            // INVARIANT 2: Every single caller received the exact same coalesced receipt
            assertThat(distinctResults).containsExactly("RECEIPT-1");
        }
    }

    @Test
    @DisplayName("Failure Eviction: Failed execution removes key so subsequent retry succeeds")
    void evictsKeyWhenActionThrowsException() {
        IdempotencyLedger<String> ledger = new IdempotencyLedger<>();
        AtomicInteger attempts = new AtomicInteger(0);

        // Attempt 1 fails with transient network error
        assertThatThrownBy(() -> ledger.executeOnce("tx-retry-1", () -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("Gateway Timeout");
        })).isInstanceOf(IllegalStateException.class);

        // Ledger must NOT retain a poisoned failed key
        assertThat(ledger.trackedKeyCount()).isZero();

        // Attempt 2 with the same key must succeed cleanly
        String result = ledger.executeOnce("tx-retry-1", () -> {
            attempts.incrementAndGet();
            return "SUCCESS_ON_RETRY";
        });

        assertThat(result).isEqualTo("SUCCESS_ON_RETRY");
        assertThat(attempts.get()).isEqualTo(2);
    }

    // =========================================================================
    // PART B: PROPERTY-BASED FUZZING & SHRINKING (jqwik @Property)
    // =========================================================================

    /**
     * WHY RL VERIFIERS LOVE jqwik:
     * Instead of hardcoding 3 test keys, jqwik generates 200 random lists of keys
     * (containing duplicates, varying lengths, and different concurrency levels).
     *
     * UNIVERSAL INVARIANT:
     * For ANY list of incoming requests, the number of times the underlying action runs
     * MUST ALWAYS EQUAL the number of DISTINCT keys in that list!
     *
     * If a bug exists, jqwik automatically "shrinks" a 50-element failing list down to
     * the smallest possible counterexample (e.g., `["a", "a"]`) and prints a deterministic seed.
     */
    @Property(tries = 200)
    void totalExecutionsAlwaysEqualsDistinctKeyCount(
        @ForAll @Size(min = 1, max = 50) List<@AlphaChars @StringLength(min = 1, max = 5) String> incomingKeys,
        @ForAll @IntRange(min = 2, max = 16) int parallelism
    ) throws Exception {
        IdempotencyLedger<String> ledger = new IdempotencyLedger<>();
        AtomicInteger totalActionExecutions = new AtomicInteger(0);

        try (ExecutorService pool = Executors.newFixedThreadPool(parallelism)) {
            List<Callable<String>> tasks = incomingKeys.stream()
                .<Callable<String>>map(key -> () -> ledger.executeOnce(key, () -> {
                    totalActionExecutions.incrementAndGet();
                    return "PROCESSED:" + key;
                }))
                .toList();

            List<Future<String>> results = pool.invokeAll(tasks);
            for (Future<String> f : results) {
                assertThat(f.get()).startsWith("PROCESSED:");
            }
        }

        long expectedDistinctExecutions = incomingKeys.stream().distinct().count();

        // Core Property Invariant
        assertThat((long) totalActionExecutions.get())
            .as("Executions must match distinct keys for input: %s", incomingKeys)
            .isEqualTo(expectedDistinctExecutions);

        assertThat((long) ledger.trackedKeyCount()).isEqualTo(expectedDistinctExecutions);
    }
}
