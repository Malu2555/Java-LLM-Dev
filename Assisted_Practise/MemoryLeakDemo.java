import java.util.HashMap;
import java.util.Map;

public class MemoryLeakDemo {

    // 1. GC ROOT ANCHOR: Because this Map is `static`, it lives on the Class metadata
    //    and acts as a permanent GC Root. Anything inside it can NEVER be garbage collected.
    private static final Map<UserSessionKey, byte[]> SESSION_CACHE = new HashMap<>();

    // 1 MB payload per entry
    private static final int ONE_MEGABYTE = 1024 * 1024;

    public static void main(String[] args) throws InterruptedException {
        System.out.println("🧠 Starting MemoryLeakDemo on PID: " + ProcessHandle.current().pid());
        System.out.println("⚠️  Simulating repeated cache updates for the SAME user ID...\n");

        int iteration = 0;
        while (true) {
            iteration++;

            // BUG: We expect `put()` to overwrite the previous 1MB entry for "user-42".
            // Because `UserSessionKey` forgot to override `equals()` and `hashCode()`,
            // `HashMap` treats every `new UserSessionKey("user-42")` as a brand-new key!
            UserSessionKey key = new UserSessionKey("user-42");
            byte[] payload = new byte[ONE_MEGABYTE];

            SESSION_CACHE.put(key, payload);

            if (iteration % 10 == 0) {
                long usedMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / ONE_MEGABYTE;
                System.out.printf("Iteration %d | Map Size: %d entries | Heap Used: ~%d MB%n",
                        iteration, SESSION_CACHE.size(), usedMb);
            }

            // Slight pause so you have time to run live CLI diagnostics (`jstat`, `jcmd`)
            // before the JVM crashes with OutOfMemoryError!
            Thread.sleep(50);
        }
    }

    /**
     * THE LEAK CULPRIT:
     * Inherits Object.hashCode() (memory-address based) and Object.equals() (==).
     * Two instances with the exact same `userId` are never considered equal!
     */
    static class UserSessionKey {
        private final String userId;

        UserSessionKey(String userId) {
            this.userId = userId;
        }

        // MISSING: @Override public boolean equals(Object o) { ... }
        // MISSING: @Override public int hashCode() { ... }
    }

    /* =========================================================================
     * 🚀 STEP 1: RUN WITH A TIGHT HEAP, JFR & AUTO-HEAP-DUMP ENABLED
     * =========================================================================
     *
     * Run this single command to cap the heap at 64MB, record Java Flight Recorder (JFR)
     * telemetry continuously, and automatically dump the heap upon OutOfMemoryError:
     *
     *   $ java -Xmx64m \
     *          -XX:+HeapDumpOnOutOfMemoryError \
     *          -XX:HeapDumpPath=./leak_crash.hprof \
     *          -XX:StartFlightRecording=filename=leak_recording.jfr,dumponexit=true,settings=profile \
     *          MemoryLeakDemo.java
     *
     * (Wait ~3-4 seconds: the JVM will throw `java.lang.OutOfMemoryError: Java heap space`
     *  and write both `leak_crash.hprof` and `leak_recording.jfr` to disk.)
     *
     * =========================================================================
     * 🔍 STEP 2: INSPECT LIVE & POST-MORTEM USING JDK CLI TOOLS
     * =========================================================================
     *
     * --- A. LIVE MONITORING (While the app is still running) ---
     *
     * 1. Watch Garbage Collection thrashing in real time (`jstat`):
     *      $ jstat -gcutil $(jps | grep MemoryLeakDemo | awk '{print $1}') 500ms
     *    Look for: `O` (Old Gen) hitting 99.99% and `FGC` / `FGCT` (Full GC count/time)
     *    spiking rapidly while reclaiming almost zero memory.
     *
     * 2. Print a live class histogram without stopping the app (`jcmd`):
     *      $ jcmd $(jps | grep MemoryLeakDemo | awk '{print $1}') GC.class_histogram | head -n 15
     *    Look for: `[B` (byte arrays) and `MemoryLeakDemo$UserSessionKey` climbing steadily
     *    at the top of the histogram.
     *
     * --- B. POST-MORTEM JFR ANALYSIS (`jfr` CLI tool - built into JDK 17/21/25) ---
     *
     * 3. Inspect JFR summary & Old Object Sample events (tracks leaking allocations!):
     *      $ jfr summary leak_recording.jfr
     *      $ jfr print --events jdk.OldObjectSample leak_recording.jfr
     *      $ jfr print --events jdk.GarbageCollection leak_recording.jfr | tail -n 30
     *    Look for: `jdk.OldObjectSample` pinpoints the exact allocation stack trace
     *    (`MemoryLeakDemo.main`) where the surviving 1MB `byte[]` arrays were created!
     *
     * --- C. POST-MORTEM HEAP DUMP ANALYSIS (`jhsdb` / `jmap` / Eclipse MAT) ---
     *
     * 4. Inspect the `.hprof` crash dump directly from the CLI using `jhsdb` (JDK 9+):
     *      $ jhsdb jmap --heap --exe $(which java) --core leak_crash.hprof
     *      $ jhsdb jmap --histo --exe $(which java) --core leak_crash.hprof | head -n 20
     *
     *    (Note: In JDK 25, `jhsdb jmap --histo` works directly on `.hprof` files via
     *     the Serviceability Agent, or you can open `leak_crash.hprof` in Eclipse MAT /
     *     VisualVM to trace the "Dominator Tree" -> `MemoryLeakDemo.SESSION_CACHE`.)
     *
     * =========================================================================
     * ✅ STEP 3: HOW TO FIX IT (3 PRODUCTION FIXES)
     * =========================================================================
     *
     * 1. Value Equality on the Key (Root Cause Fix):
     *    Convert `UserSessionKey` to a Java `record UserSessionKey(String userId) {}`
     *    (records auto-generate proper `equals()` and `hashCode()`) or explicitly override both.
     *
     * 2. Bound the Cache Size (Defensive Architecture Fix):
     *    Never use an unbounded `static HashMap` as a cache. Use Caffeine (`Caffeine.newBuilder()
     *    .maximumSize(10_000).expireAfterAccess(Duration.ofMinutes(10)).build()`) or a
     *    `LinkedHashMap` with `removeEldestEntry(...)`.
     */
}
