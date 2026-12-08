import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Acceptance test for ConcurrentLruCache.
 * 
 * SPEC REQUIREMENTS:
 * - Spin 50 threads performing 100,000 random get and put operations
 * - Cache capacity = 100
 * - Assert:
 *   1. No NullPointerException or corrupted doubly-linked list cycles
 *   2. map.size() never exceeds 100
 *   3. map.size() always equals the exact count of nodes in linked list
 */
public class ConcurrentLruCacheTest {

    private static final int CAPACITY = 100;
    private static final int THREAD_COUNT = 50;
    private static final int OPERATIONS_PER_THREAD = 100_000;
    private static final int KEY_RANGE = 200; // Keys 0-199 (larger than capacity to force evictions)

    public static void main(String[] args) throws InterruptedException {
        System.out.println("=== ConcurrentLruCache Acceptance Test ===");
        System.out.println("Capacity: " + CAPACITY);
        System.out.println("Threads: " + THREAD_COUNT);
        System.out.println("Operations per thread: " + OPERATIONS_PER_THREAD);
        System.out.println("Key range: 0-" + (KEY_RANGE - 1));
        System.out.println("Total operations: " + (THREAD_COUNT * OPERATIONS_PER_THREAD));
        System.out.println();

        ConcurrentLruCache<Integer, String> cache = new ConcurrentLruCache<>(CAPACITY);
        Random random = new Random();
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch endLatch = new CountDownLatch(THREAD_COUNT);
        
        AtomicInteger totalGets = new AtomicInteger(0);
        AtomicInteger totalPuts = new AtomicInteger(0);
        AtomicInteger errors = new AtomicInteger(0);
        AtomicInteger maxSizeObserved = new AtomicInteger(0);

        ExecutorService executor = Executors.newFixedThreadPool(THREAD_COUNT);

        for (int t = 0; t < THREAD_COUNT; t++) {
            final int threadId = t;
            executor.submit(() -> {
                try {
                    startLatch.await(); // Wait for all threads to be ready
                    
                    ThreadLocalRandom tlr = ThreadLocalRandom.current();
                    
                    for (int i = 0; i < OPERATIONS_PER_THREAD; i++) {
                        int key = tlr.nextInt(KEY_RANGE);
                        boolean isGet = tlr.nextBoolean(); // 50/50 get vs put
                        
                        if (isGet) {
                            cache.get(key);
                            totalGets.incrementAndGet();
                        } else {
                            cache.put(key, "value-" + key + "-" + threadId + "-" + i);
                            totalPuts.incrementAndGet();
                        }
                        
                        // Track max size observed (approximate, not atomic with operations)
                        int currentSize = cache.size();
                        maxSizeObserved.updateAndGet(prev -> Math.max(prev, currentSize));
                        
                        // Periodic invariant check (every 1000 ops)
                        if (i % 1000 == 0) {
                            if (!cache.validateInvariants()) {
                                errors.incrementAndGet();
                                System.err.println("Thread " + threadId + ": Invariant violation at op " + i);
                            }
                        }
                    }
                } catch (Exception e) {
                    errors.incrementAndGet();
                    System.err.println("Thread " + threadId + " error: " + e.getMessage());
                    e.printStackTrace();
                } finally {
                    endLatch.countDown();
                }
            });
        }

        long startTime = System.nanoTime();
        startLatch.countDown(); // Release all threads
        endLatch.await(); // Wait for all threads to complete
        long endTime = System.nanoTime();

        executor.shutdown();
        executor.awaitTermination(10, TimeUnit.SECONDS);

        double elapsedSeconds = (endTime - startTime) / 1_000_000_000.0;
        long totalOps = totalGets.get() + totalPuts.get();

        System.out.println("=== RESULTS ===");
        System.out.printf("Elapsed time: %.3f seconds%n", elapsedSeconds);
        System.out.println("Total operations: " + totalOps);
        System.out.println("  Gets: " + totalGets.get());
        System.out.println("  Puts: " + totalPuts.get());
        System.out.println("Throughput: " + String.format("%,.0f", totalOps / elapsedSeconds) + " ops/sec");
        System.out.println("Errors: " + errors.get());
        System.out.println("Max size observed: " + maxSizeObserved.get());
        System.out.println("Final cache size: " + cache.size());
        System.out.println();

        // Final invariant validation
        System.out.println("=== FINAL INVARIANT CHECK ===");
        boolean finalValid = cache.validateInvariants();
        System.out.println("Invariants valid: " + finalValid);
        
        // Assertions
        System.out.println();
        System.out.println("=== ASSERTIONS ===");
        
        boolean pass = true;
        
        // 1. No errors (NPE, corrupted list)
        if (errors.get() == 0) {
            System.out.println("PASS: No NullPointerException or corrupted list cycles");
        } else {
            System.out.println("FAIL: " + errors.get() + " errors occurred");
            pass = false;
        }
        
        // 2. map.size() never exceeds capacity
        if (maxSizeObserved.get() <= CAPACITY) {
            System.out.println("PASS: map.size() never exceeded " + CAPACITY + " (max observed: " + maxSizeObserved.get() + ")");
        } else {
            System.out.println("FAIL: map.size() exceeded capacity! Max observed: " + maxSizeObserved.get());
            pass = false;
        }
        
        // 3. Final size <= capacity
        if (cache.size() <= CAPACITY) {
            System.out.println("PASS: Final size " + cache.size() + " <= " + CAPACITY);
        } else {
            System.out.println("FAIL: Final size " + cache.size() + " > " + CAPACITY);
            pass = false;
        }
        
        // 4. Final invariants hold
        if (finalValid) {
            System.out.println("PASS: Final invariants hold (map.size == list node count, no cycles, all nodes reachable)");
        } else {
            System.out.println("FAIL: Final invariants violated");
            pass = false;
        }

        System.out.println();
        if (pass) {
            System.out.println("=== ALL ACCEPTANCE TESTS PASSED ===");
        } else {
            System.out.println("=== SOME TESTS FAILED ===");
            System.exit(1);
        }
    }
}