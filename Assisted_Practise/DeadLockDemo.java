import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

public class DeadlockDemo {

    // Two distinct ReentrantLocks representing shared resources (e.g., Account A & Account B)
    private static final Lock lockA = new ReentrantLock();
    private static final Lock lockB = new ReentrantLock();

    // Tie-breaker lock used ONLY in the rare event two distinct objects share the exact
    // same System.identityHashCode() (explained in the fix section below).
    private static final Lock TIE_BREAKER_LOCK = new ReentrantLock();

    public static void main(String[] args) {
        System.out.println("🔒 Starting DeadlockDemo on PID: " + ProcessHandle.current().pid());
        System.out.println("⚠️  Threads will intentionally deadlock in ~100ms. Keep this terminal open!\n");

        // Thread-1 attempts to acquire: lockA -> lockB
        Thread thread1 = new Thread(() -> {
            acquireInDeadlockOrder(lockA, lockB, "Lock-A", "Lock-B");
        }, "Worker-Thread-1");

        // Thread-2 attempts to acquire: lockB -> lockA (Opposite order = Circular Wait)
        Thread thread2 = new Thread(() -> {
            acquireInDeadlockOrder(lockB, lockA, "Lock-B", "Lock-A");
        }, "Worker-Thread-2");

        thread1.start();
        thread2.start();
    }

    /**
     * BUGGY IMPLEMENTATION: Acquires locks in whatever order the caller passes them.
     */
    private static void acquireInDeadlockOrder(Lock first, Lock second, String firstName, String secondName) {
        String threadName = Thread.currentThread().getName();

        first.lock();
        try {
            System.out.println(threadName + " acquired " + firstName);

            // Sleep 100ms to guarantee the other thread acquires its first lock,
            // making the deadlock 100% deterministic for our forensics lab.
            Thread.sleep(100);

            System.out.println(threadName + " waiting to acquire " + secondName + "...");
            second.lock(); // <-- PERMANENT BLOCK (DEADLOCK) HAPPENS HERE
            try {
                System.out.println(threadName + " acquired both locks! (You will never see this)");
            } finally {
                second.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            first.unlock();
        }
    }

    /* =========================================================================
     * 🛠️  HOW TO SOLVE & DEBUG THIS USING THE CLI (INTERVIEW FORENSICS PLAYBOOK)
     * =========================================================================
     *
     * STEP 1: Compile & Run in one command (Java 11+ single-file source execution)
     *   $ java DeadlockDemo.java
     *   (Note: Leave this terminal hanging; open a second terminal for forensics.)
     *
     * STEP 2: Find the Process ID (PID) of the hung JVM using `jps`
     *   $ jps -l
     *   Output example:
     *     48291 DeadlockDemo
     *
     * STEP 3: Capture a Thread Dump & Run Deadlock Detection (`jcmd` or `jstack`)
     *   Option A (Modern recommended tool - `jcmd`):
     *     $ jcmd 48291 Thread.print
     *
     *   Option B (Classic CLI tool - `jstack`):
     *     $ jstack 48291 > thread_dump.txt
     *     $ grep -A 30 "Found one Java-level deadlock" thread_dump.txt
     *
     *   Option C (One-liner combining `jps` + `jcmd` without manually copying the PID):
     *     $ jcmd $(jps | grep DeadlockDemo | awk '{print $1}') Thread.print | grep -A 25 "deadlock"
     *
     * STEP 4: What to look for in the `jcmd` / `jstack` output
     *   1. Thread States: Both "Worker-Thread-1" and "Worker-Thread-2" will be in state:
     *        java.lang.Thread.State: WAITING (parking)
     *      (Note: `synchronized` shows BLOCKED, whereas `ReentrantLock` shows WAITING (parking)
     *       inside `Unsafe.park` -> `AbstractQueuedSynchronizer.acquire`!)
     *   2. Bottom of the dump: The JVM explicitly prints:
     *        "Found one Java-level deadlock:"
     *        "Worker-Thread-1": waiting to lock monitor / ReentrantLock owned by "Worker-Thread-2"
     *        "Worker-Thread-2": waiting to lock monitor / ReentrantLock owned by "Worker-Thread-1"
     *
     *   (Bonus CLI tool: If you don't have JDK tools installed on a stripped container,
     *    send SIGQUIT to the JVM: `kill -3 48291` — it prints the thread dump to stdout!)
     *
     * =========================================================================
     * ✅ HOW WE FIX IT: DETERMINISTIC LOCK ORDERING (System.identityHashCode)
     * =========================================================================
     *
     * Root Cause: Coffman's 4th condition for deadlock is "Circular Wait" (T1 holds A
     * wants B; T2 holds B wants A).
     *
     * Fix: Force EVERY thread to acquire locks in the exact same global order,
     * regardless of argument order, by sorting them via System.identityHashCode().
     * (We use identityHashCode instead of .hashCode() because user objects might
     * override .hashCode() with mutable fields or identical values).
     *
     * --- FIXED CODE ---
     *
     * private static void acquireSafely(Lock lock1, Lock lock2, Runnable criticalSection) {
     *     int hash1 = System.identityHashCode(lock1);
     *     int hash2 = System.identityHashCode(lock2);
     *
     *     if (hash1 < hash2) {
     *         lock1.lock();
     *         try {
     *             lock2.lock();
     *             try {
     *                 criticalSection.run();
     *             } finally {
     *                 lock2.unlock();
     *             }
     *         } finally {
     *             lock1.unlock();
     *         }
     *     } else if (hash1 > hash2) {
     *         // Reverse the acquisition order so ALL threads acquire the lower hash first!
     *         lock2.lock();
     *         try {
     *             lock1.lock();
     *             try {
     *                 criticalSection.run();
     *             } finally {
     *                 lock1.unlock();
     *             }
     *         } finally {
     *             lock2.unlock();
     *         }
     *     } else {
     *         // RARE EDGE CASE (Hash Collision): Two distinct objects have the same
     *         // identityHashCode. Acquire a global tie-breaker lock first to serialize them.
     *         TIE_BREAKER_LOCK.lock();
     *         try {
     *             lock1.lock();
     *             try {
     *                 lock2.lock();
     *                 try {
     *                     criticalSection.run();
     *                 } finally {
     *                     lock2.unlock();
     *                 }
     *             } finally {
     *                 lock1.unlock();
     *             }
     *         } finally {
     *             TIE_BREAKER_LOCK.unlock();
     *         }
     *     }
     * }
     */
}
