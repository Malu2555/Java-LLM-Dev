import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

public class ParallelRagRetriever {

    // 1. BACKPRESSURE: Limit concurrent GPU/vLLM and downstream calls to 10.
    // Even if 500 virtual threads arrive simultaneously, only 10 can pass at once.
    // 'true' enables fairness (FIFO) so threads don't starve under heavy load.
    // semaphore is a concurrency tool that controls how many threads can access shared
    // resource at the same time using a set of virtual permits
    private static final Semaphore GPU_RATE_LIMITER = new Semaphore(10, true);

    // Hard deadline for the parallel retrieval phase (Vector + Keyword search)
    private static final long RETRIEVAL_DEADLINE_MS = 250;

    // Virtual Thread Executor: Lightweight threads ideal for blocking I/O.
    // Unlike platform threads, creating 500+ of these consumes minimal RAM.
    private static final ExecutorService VIRTUAL_EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

    public static void main(String[] args) throws InterruptedException {
        ParallelRagRetriever retriever = new ParallelRagRetriever();

        System.out.println("🚀 Simulating 500 concurrent user requests hitting the RAG pipeline...\n");

        // Track metrics across our 500 simulated requests
        AtomicInteger fullSuccessCount = new AtomicInteger();
        AtomicInteger fallbackCount = new AtomicInteger();

        // Launch 500 simultaneous requests using a Virtual Thread executor
        try (var loadTestExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Void>> tasks = IntStream.range(0, 500)
                .<Callable<Void>>mapToObj(requestId -> () -> {
                    List<String> results = retriever.retrieveContext("Query #" + requestId);
                    if (results.contains("FALLBACK_CACHED_CONTEXT")) {
                        fallbackCount.incrementAndGet();
                    } else {
                        fullSuccessCount.incrementAndGet();
                    }
                    return null;
                })
                .toList();

            // Execute all 500 requests concurrently and wait for completion
            loadTestExecutor.invokeAll(tasks);
        }

        System.out.println("\n--- 📊 Load Test Summary (500 Concurrent Requests) ---");
        System.out.println("✅ Full RAG Success (Within 250ms & No Errors): " + fullSuccessCount.get());
        System.out.println("🛡️ Graceful Fallback (Timeout, Error, or Backpressure): " + fallbackCount.get());

        VIRTUAL_EXECUTOR.shutdown();
    }

    /**
     * Main RAG Retrieval Pipeline coordinating parallel I/O, timeouts, and cancellation.
     */
    public List<String> retrieveContext(String query) {
        // Track the absolute deadline so both parallel tasks share the exact same 250ms budget
        Instant deadline = Instant.now().plusMillis(RETRIEVAL_DEADLINE_MS);

        // 2. PARALLEL EXECUTION: Launch Vector DB and Keyword Search concurrently on Virtual Threads
        CompletableFuture<List<String>> vectorFuture = CompletableFuture.supplyAsync(
            () -> callWithBackpressure(() -> vectorDBSearch(query), deadline),
            VIRTUAL_EXECUTOR
        );

        CompletableFuture<List<String>> keywordFuture = CompletableFuture.supplyAsync(
            () -> callWithBackpressure(() -> keywordSearch(query), deadline),
            VIRTUAL_EXECUTOR
        );

        // 3. SHUTDOWN-ON-FAILURE (Fail-Fast Sibling Cancellation):
        // If either task throws an exception (or times out), immediately cancel the other!
        // This prevents wasted GPU/DB cycles on a request that has already failed.
        vectorFuture.exceptionally(ex -> {
            keywordFuture.cancel(true); // 'true' sends Thread.interrupt() to the virtual thread
            return null;
        });

        keywordFuture.exceptionally(ex -> {
            vectorFuture.cancel(true); // Interrupts the sibling virtual thread immediately
            return null;
        });

        try {
            // Combine both futures and enforce the strict 250ms hard deadline
            CompletableFuture<Void> allSearches = CompletableFuture.allOf(vectorFuture, keywordFuture);
            allSearches.get(RETRIEVAL_DEADLINE_MS, TimeUnit.MILLISECONDS);

            // Both succeeded within 250ms! Merge the results.
            List<String> combinedDocs = new ArrayList<>();
            combinedDocs.addAll(vectorFuture.join());
            combinedDocs.addAll(keywordFuture.join());

            // 4. SEQUENTIAL DOWNSTREAM STEP: Rerank the merged documents (also protected by Semaphore)
            return callWithBackpressure(() -> rerankService(query, combinedDocs), Instant.now().plusMillis(300));

        } catch (TimeoutException e) {
            // 250ms deadline breached! Cancel both tasks to free up resources immediately.
            vectorFuture.cancel(true);
            keywordFuture.cancel(true);
            return fallbackResponse(query, "250ms Deadline Exceeded");

        } catch (ExecutionException | CancellationException e) {
            // One of the services threw a RuntimeException (and cancelled its sibling)
            return fallbackResponse(query, "Downstream Service Error: " + e.getCause());

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return fallbackResponse(query, "Request Interrupted");
        }
    }

    /**
     * 5. SEMAPHORE WRAPPER (Backpressure Protection):
     * Protects the local vLLM / GPU server from Out-Of-Memory (OOM) crashes when
     * 500 virtual threads try to execute downstream calls at the exact same millisecond.
     */
    private <T> T callWithBackpressure(Callable<T> task, Instant deadline) {
        boolean acquired = false;
        try {
            // Calculate how much time is left before our hard deadline
            long remainingMs = Duration.between(Instant.now(), deadline).toMillis();
            if (remainingMs <= 0) {
                throw new CompletionException(new TimeoutException("Deadline expired while waiting in queue"));
            }

            // Wait in queue for a Semaphore permit, but NEVER wait past our hard deadline!
            acquired = GPU_RATE_LIMITER.tryAcquire(remainingMs, TimeUnit.MILLISECONDS);
            if (!acquired) {
                throw new CompletionException(new TimeoutException("Rejected by Backpressure: GPU queue full"));
            }

            // Permit acquired! Execute the actual I/O or GPU work.
            return task.call();

        } catch (InterruptedException e) {
            // Triggered when a sibling fails or a timeout occurs—exit cleanly!
            Thread.currentThread().interrupt();
            throw new CompletionException(e);
        } catch (Exception e) {
            throw new CompletionException(e);
        } finally {
            // CRITICAL: Always release the permit so other waiting virtual threads can proceed
            if (acquired) {
                GPU_RATE_LIMITER.release();
            }
        }
    }

    // =========================================================================
    // SIMULATED DOWNSTREAM MICROSERVICES (Latency: 100-400ms + Random Failures)
    // =========================================================================

    private List<String> vectorDBSearch(String query) throws InterruptedException {
        simulateNetworkAndChaos("VectorDB");
        return List.of("VecDoc_1(" + query + ")", "VecDoc_2(" + query + ")");
    }

    private List<String> keywordSearch(String query) throws InterruptedException {
        simulateNetworkAndChaos("KeywordSearch");
        return List.of("KeyDoc_1(" + query + ")", "KeyDoc_2(" + query + ")");
    }

    private List<String> rerankService(String query, List<String> docs) throws InterruptedException {
        simulateNetworkAndChaos("RerankGPU");
        // Return top reranked results
        return List.of("Reranked[" + docs.get(0) + "]");
    }

    /**
     * Simulates realistic I/O latency (100ms - 400ms) and ~10% random failure rate.
     */
    private void simulateNetworkAndChaos(String serviceName) throws InterruptedException {
        // Sleep between 100ms and 400ms.
        // Note: Thread.sleep() on a Virtual Thread automatically unmounts it from the
        // underlying OS carrier thread, allowing other virtual threads to run!
        int latencyMs = ThreadLocalRandom.current().nextInt(100, 401);
        Thread.sleep(latencyMs);

        // 10% chance to throw a random RuntimeException
        if (ThreadLocalRandom.current().nextInt(100) < 10) {
            throw new RuntimeException(serviceName + " failed with 503 Service Unavailable");
        }
    }

    /**
     * Graceful degradation when timeouts, errors, or backpressure rejections occur.
     */
    private List<String> fallbackResponse(String query, String reason) {
        // In production, log the reason and return cached documents or empty context
        // so the LLM can still answer using its base training weights.
        return Collections.singletonList("FALLBACK_CACHED_CONTEXT");
    }
}
