package com.sprint;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Thread-safe Idempotency Ledger (commonly used in Payment & API Gateways).
 *
 * Guarantees:
 *   1. Exactly-Once Execution: If 100 concurrent threads submit the same `idempotencyKey`
 *      at the exact same nanosecond, the underlying `action` executes ONLY ONCE.
 *   2. Result Coalescing (Singleflight): All 100 callers receive the exact same result
 *      without duplicating side effects.
 *   3. Failure Eviction: If the action throws an exception, the failed key is evicted
 *      so subsequent retries are allowed to recover.
 */
public class IdempotencyLedger<T> {

    private final ConcurrentHashMap<String, CompletableFuture<T>> inFlightOrCompleted = new ConcurrentHashMap<>();

    /**
     * Executes `action` at most once per `idempotencyKey`.
     * Concurrent callers with the same key wait on the same CompletableFuture.
     */
    public T executeOnce(String idempotencyKey, Supplier<T> action) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey must not be null or blank");
        }

        // Create a promise representing our intent to run the action
        CompletableFuture<T> newPromise = new CompletableFuture<>();

        // Atomic check-and-insert: ONLY ONE thread gets `existing == null`!
        CompletableFuture<T> existing = inFlightOrCompleted.putIfAbsent(idempotencyKey, newPromise);

        if (existing != null) {
            // Another thread already claimed this key -> coalesce onto their future!
            return existing.join();
        }

        // We won the race! Execute the side-effect action exactly once.
        try {
            T result = action.get();
            newPromise.complete(result);
            return result;
        } catch (Throwable t) {
            // Evict failed promise so future retries aren't permanently poisoned
            inFlightOrCompleted.remove(idempotencyKey, newPromise);
            newPromise.completeExceptionally(t);
            throw t;
        }
    }

    public int trackedKeyCount() {
        return inFlightOrCompleted.size();
    }
}
// This is Property-Based Testing with jqwik(Anti-Cheat Verifiers)
/**
 * WHY THESE TYPE OF TESTS-An AI model solving your task can inspect public error messages
 * or guess a few hardcoded cases.Property based tests generate 1000+ randomized edge cases
 * to verify mathematical invariants
 */
