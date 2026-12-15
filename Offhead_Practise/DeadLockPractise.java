import java util.concurrent.locks.Lock;
import java util.concurrent.locks.Reentrantlock;

public class DeadLockPractise{
    // Two distinct Reentrantlocks  representing shared locks (e.g Account A ,Account B)
    private static final Lock lockA = new Reentrantlock();
    private static final Lock lockB = new Reentrantlock();

    // Tie Breaker lock used only in the rare event two distinct objects share the exact
    // same System.IdentityHashCode()(look at fix section there is an explanation)
    private static final Lock TIE_BREAKER_LOCK = new Reentrantlock();

    public static void main(String[] args) {
        System.out.println("Starting Deadlock on PID: " + ProcessHandle.current().pid());
        System.out.println("Threads will intentionally deadlock in ~100ms.Keep this terminal open!..\n");

        //Thread - 1 attempts to acquire:- lockA -> lockB
        Thread thread1 = new Thread(() ->{
            acquireInDeadLockOrder(lockB, lockA, "lock-B", "lock-A");
        }, "Worker-Thread-1");
        // Thread-2 attempts to acquire: lockB -> lockA (Opposite order = Circular Wait)
        Thread thread2 = new Thread(() ->{
            acquireInDeadLockOrder(lockA, lockB, "lock-A", "lock-B");
        }, "Worker-Thread-2");
        thread1.start();
        thread2.start();
    }
    //BUGGY implementation:Acquires locks in whatever order the caller passes them.
    private static void acquireInDeadLockOrder(Lock first, Lock second, String firstName, String secondName){
        String threadName = Thread.currentThread().getName();

        first.lock();
            try {
                System.out.println(threadName + "acquired" + firstName);
                // Sleep 100ms to guarantee the other thread acquires its first lock,
                // making the deadlock 100% deterministic for our forensics lab.
                Thread.sleep(100);

                System.out.println(threadName + " waiting to acquire " + secondName + "...");
                second.lock(); //PERMANENT BLOCK (DEADLOCK) HAPPENS HERE
                try {
                    System.out.println( threadName + "acquired both locks");
                } finally {
                second.unlock();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                first.unlock();
            }

    }
    // From the main Example look at the steps of how you are going to debug this bug
    // using cli tools
}
