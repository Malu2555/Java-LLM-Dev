import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

public class ParallelRagRetrieverPractise{
//  FIELDS
// Limit concurrent gpu/vLLm  downstream calls to a number of your choice e.g 10
// true enables fairness (FIFO)so threads don't starve under heavy load
// Semaphore=concurrency tool controlling how many threads can access a shared resource at the same time
// usiing a set of virtual permits-its from java.util.concurrent package
    private static final Semaphore GPU_RATE_LIMITER = new Semaphore(10,  true);
//Hard deadline for the parallel retrieval phase(vector + keyword search)
    private static final long RETRIEVAL_DEADLINE_MS =250;
//Virtual Thread Executor :Lightweight threads ideal for blocking I/O
// Unlike platform threads,creating 500+ of these consumes minimal RAM
// So you mitigate several things-huge memory footprints that will cause perfomance bottlenecks
    private static final ExecutorService VIRTUAL_EXECUTOR = Executor.newVirtualThreadPerTaskExecutor();

    public static void main(String[] args) throws InterruptedExeption{
        ParallelRagRetrieverPractise retriever = new ParallelRagRetrieverPractise();// local reference variable

        System.out.println("Simulating 500 concurrent user requests hitting the RAG pipeline...\n")
    //Track metric across our 500 user requests
        AtomicInteger fullSuccessCount = new AtomicInteger();
        AtomicInteger fallBackCount = new AtomicInteger();
    //Launch 500 simultaneous requests using a virtual Thread Executor
        try(var loadTestExecutor = Executor.newVirtualThreadPerTaskExecutor()){
            List<Callable<Void>> tasks = IntStream.range(0, 500)
                .<Callable<Void>> mapToObj(requestedId->()->{
                    List<String> results = retriever.retrieveContext("Query #" + requestedId);
                    if (results.contains("FALLBACK_CACHED_CONTEXT")){
                        fallBackCount.incrementAndGet();
                    }else {
                        fullSuccessCount.incrementAndGet();
                    }
                    return null;
                })
                .toList();
            //Execute all 500 concurrently and wait for completion
            loadTestExecutor.invokeAll(tasks);
        }

        System.out.println("\n---- LOAD TEST SUMMARY(500 CONCURRENT REQUESTS )----");
        System.out.println("FULL RAG SUCCESS (Within 250 ms & no errors):" + fullSuccessCount.get());

        VIRTUAL_EXECUTOR.shutdown();

    }
    /**
     * Main RAG retrieval pipeline coordinating parallel I/O, timeouts and concellations.
     */
    public List<String>retrieveContext(String query){
        //Track the absolute deadline so both parallel tasks share the exact same 250ms budget
        Instant deadline = instant.now().plusMillis(RETRIEVAL_DEADLINE_MS);

        //Parallel Execution: launch both vector db search and keyword search concurrently on virtual threads
        CompletableFuture <List<String>> vectorFuture =  CompletableFuture.supplyAsync (
            () -> callWithBackpressure(() -> vectorDBSearch(query), deadline),
            VIRTUAL_EXECUTOR

        );
        CompletableFuture <List>String>> keywordFuture = CompletableFuture.supplyAsync (
            () -> callWithBackpressure (() -> keywordSearch(query), deadline),
            VIRTUAL_EXECUTOR

        );
            //SHUTDOWN ON FAILURE:
            // If either task throws an exception (e.g timeout) immediately cancel the other
            // This saves resources by preventing wasted GPU/DB cycles on a request that has failed
            vectorFuture.exceptionally( ex ->{
                keywordFuture.cancel(true);// "true" sends Thread.Interrupt to the virtual threads
                return null;
        });
            keywordFuture.exceptionally( ex ->{
                vectorDBSearch.cancel(true); // Interrupts the sibling virtual thread immediately
                return null;// after failure return empty/null/"nothing"
        });

        try {
                //Combine both futures and enforce the strict 250 ms deadline
            CompletableFuture <void> allSearches = CompletableFuture.allOf(vectorFuture, keywordFuture);
            allSearches.get(RETRIEVAL_DEADLINE_MS,TimeUnit.MILLISECONDS);

                //both succeeded within 250ms! merge the results
            List<String> combinedDocs = new ArrayList<>();// collect them in an ArrayList
            combinedDocs.addAll(vectorFuture.join());
            combinedDocs.addAll(keywordFuture.join());

                //SEQUENTIAL DOWNSTREAM STEP: Rank the merged documents(protected by Semaphore)
            return callWithBackpressure(() -> rerankService(query,combinedDocs), instant.now().plusMillis(300));
        } catch(TimeoutException e){
                //250 ms deadline breached! Cancel both tasks to free up resources immediately-(e.g cpu spike mitigation)
            vectorFuture.cancel(true);
            keywordFuture.cancel(true);
            return fallBackResponse(query, "250 ms Deadline Exceeded");
        } catch(ExecutionException | CancellationException e){
                //One of the services threw a RuntimeException and cancelled its sibling
            return fallBackResponse(query, "Downstream service error", + e.getCause());
        } catch(InterruptedExeption e) {
            Thread.currentThread().Interrupt();
            return fallBackResponse(query, "Response Interrupted");// try--catch exceptions are for handling runtime errors gracefully
        }
    }

    /**
     * SEMAPHORE WRAPPER (BackPressure protection)
     * Protects the local vLMM/GPU server from out of memory crashes (OOM)when 500 virtual threads
     * try to execute downstream calls at the same exact millisecond
     */
    private <T> T callWithBackpressure(callable <T> task, Instant deadline){
        boolean acquired = false;
        try {
            //Calculate the time remaining before our hard deadline
            long remainingMs = Duration between(Instant.now(),deadline.toMillis());
            if(remaining <= 0) {
                throw new CompletionException(new TimeoutException("Deadline expired while waiting in queue"));
            }
            //wait in queue for a semaphore permit,but never wait past our deadline!
            acquired = GPU_RATE_LIMITER.tryAcquire(remainingMs,TimeUnit.MILLISECONDS);
            if(!acquired) {
                throw new CompletionException(new TimeoutException("Rejected By BackPressure : GPU queue full"));
            }
            //permit acquired! execute the actual I/O or GPU Work
            return task.call();
        } catch (InterruptedException e){
            //Triggered when a sibling fails or a timeout occurs exit-only
            Thread.currentThread.Interrupt();
            throw new CompletionException (e);
        } finally {
            //CRITICAL:Always release the permit so that other waiting virtual  threads can proceed
            if (acquired) {
                GPU_RATE_LIMITER.release();
            }
        }

    }
    //SIMULATED DOWNSTREAM MICROSERVICES (LATENCY 100 to 400ms + random failures)
    private List<String> vectorDBSearch(String query) throws InterruptedException{
        simulateNetworkAndChaos("vectorDB");
        return List.of("VecDoc_1(" + query +")", "VecDoc(" + query + ")");
    }
    private List<String> keywordSearch(String query) throws InterruptedException{
        simulateNetworkAndChaos("keywordSearch");
        return List.of("KeyDoc_1(" + query + ")", "KeyDoc_2("+ query +")");
    }
    private List<String> rerankService(String query, List<String> docs) throws InterruptedException{
        simulateNetworkAndChaos("RerankGPU");
        return  List.of("Reranked [" + docs.get(0) + "]");
    }
    /**
     * Simulates realistic I/O LATENCY (100-400ms) and ~10% random failure rate
     */
    private void simulateNetworkAndChaos(String serviceName) throws InterruptedException{
        //Sleep  between 100 ms and 400 ms
        // Note: Thread.sleep() on a virtual thread automatically unmounts it from the underlying
        // OS carrier thread,allowing other virtual threads to run!
        int latencyMs = ThreadLocalrandom.current().nextInt(100,401);
        Thread.sleep(latencyMs);

        //10% chance to throw a RuntimeException
        if  ThreadLocalrandom.current().nextInt(100)< 10){
            throw new RuntimeException(serviceName + "failed with 503 service unvailable");
        }
    }
    //Graceful degradation when timeouts,errors or backpressure rejections occur
    private List<String> fallBackResponse(String query, String reason) {
        //In production, log the  reason and return cached documents or empty retrieveContext
        // So the LLm can answer using its base training weights.
        return Collections.SingletonList("FALLBACK_CACHED_CONTEXT");
    }
}
