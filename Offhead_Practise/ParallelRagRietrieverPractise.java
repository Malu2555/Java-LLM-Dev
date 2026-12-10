import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

public class ParallelRagRietrieverPractise{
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

    public static void main(Strings[] args) throws InterruptedExeption{
        ParallelRagRietrieverPractise rietriever = new ParallelRagRietrieverPractise();// local reference variable

    System.Out.Println("Simulating 500 concurrent user requests hitting the RAG pipeline...\n")
    //Track metric across our 500 user requests
    AtomicInteger fullSuccessCount = new AtomicInteger();
    Atomicinteger fallBackCount = new AtomicInteger();
    }
}
