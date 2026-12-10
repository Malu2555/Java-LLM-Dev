import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

public class CpuSpikeDemo {

    // VULNERABLE REGEX: Nested quantifiers `(a+)+$` cause exponential backtracking O(2^n)
    // whenever a string almost matches (many 'a's) followed by a non-matching character ('!').
    private static final Pattern EVIL_REGEX = Pattern.compile("^(a+)+$");

    public static void main(String[] args) {
        System.out.println("🔥 Starting CpuSpikeDemo on PID: " + ProcessHandle.current().pid());
        System.out.println("⚠️  One worker thread will burn 100% CPU while others remain healthy.\n");

        // Use named platform threads so OS thread IDs (TIDs) map 1:1 to JVM threads in `top -H`
        ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r);
            t.setName("App-Worker-" + t.threadId());
            return t;
        });

        // 3 Healthy Workers: Doing normal, low-CPU I/O work
        for (int i = 0; i < 3; i++) {
            pool.submit(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        // Simulates normal idle/waiting request handler
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
        }

        // 1 Rogue Worker: Hits a malicious/unvalidated payload causing 100% CPU burn
        pool.submit(() -> {
            // 35 'a's followed by '!' triggers ~34 billion backtracking steps!
            String maliciousInput = "a".repeat(35) + "!";
            System.out.println("🚨 [" + Thread.currentThread().getName() + "] Processing suspicious payload...");

            while (!Thread.currentThread().isInterrupted()) {
                // CPU pegs at 100% of one core inside java.util.regex.Pattern
                EVIL_REGEX.matcher(maliciousInput).matches();
            }
        });
    }

    /* =========================================================================
     * 🛠️  HOW TO SOLVE & DEBUG HIGH CPU USING THE CLI (FORENSICS PLAYBOOK)
     * =========================================================================
     *
     * STEP 1: Run the app in one terminal
     *   $ java CpuSpikeDemo.java
     *   (Open a second terminal for live CPU forensics.)
     *
     * STEP 2: Find the Java Process ID (PID)
     *   $ jps -l
     *   Output example:
     *     51042 CpuSpikeDemo
     *
     * STEP 3: Identify the EXACT OS Thread ID (TID) burning CPU (`top` or `ps`)
     *   On Linux:
     *     $ top -H -p 51042
     *     (Press 'H' if not already showing threads; look at the top row with ~99.9% CPU.)
     *     Example output:
     *       PID    USER   PR  NI   VIRT   RES   SHR S  %CPU  %MEM     TIME+ COMMAND
     *       51059  user   20   0   4.2g   48m   22m R  99.8   0.3   0:14.22 App-Worker-24
     *
     *   Alternative non-interactive CLI one-liner (Linux):
     *     $ ps -Lo pid,tid,%cpu,comm -p 51042 --sort=-%cpu | head -n 5
     *
     *   (Note for macOS users: `top -l 1 -pid 51042 -stats pid,th,cpu` or use JFR below,
     *    as macOS doesn't expose Linux-style TIDs directly in `jstack`.)
     *
     * STEP 4: Convert the hot decimal TID (51059) to Hexadecimal (`nid`)
     *   JVM thread dumps print native OS thread IDs in lowercase hex as `nid=0x...`
     *     $ printf "0x%x\n" 51059
     *     Output:
     *       0xc773
     *
     * STEP 5: Capture a Thread Dump & grep for `nid=0xc773` (`jcmd` or `jstack`)
     *     $ jcmd 51042 Thread.print | grep -A 25 "nid=0xc773"
     *
     *   What you will see in the stack trace:
     *     "App-Worker-24" #24 [51059] prio=5 os_prio=0 tid=... nid=0xc773 runnable
     *        java.lang.Thread.State: RUNNABLE
     *         at java.util.regex.Pattern$Branch.match(Pattern.java:...)
     *         at java.util.regex.Pattern$GroupHead.match(Pattern.java:...)
     *         at CpuSpikeDemo.lambda$main$1(CpuSpikeDemo.java:43)
     *
     *   --> BINGO! You just pinpointed the exact line of Java code burning 100% CPU
     *       in a live production JVM without restarting or attaching a debugger.
     *
     * =========================================================================
     * 📊 BONUS: LOW-OVERHEAD CPU PROFILING WITH JAVA FLIGHT RECORDER (JFR)
     * =========================================================================
     *
     * If CPU spikes are intermittent (too brief to catch manually with `top` + `jstack`),
     * attach a 15-second JFR CPU profile dynamically to the running PID:
     *
     *   $ jcmd 51042 JFR.start name=cpu_spike settings=profile duration=15s filename=cpu_spike.jfr
     *   (Wait 15 seconds for recording to finish, then inspect hotspots in CLI:)
     *   $ jfr view hot-methods cpu_spike.jfr
     *   $ jfr print --events jdk.ExecutionSample cpu_spike.jfr | head -n 40
     *
     * (`jfr view hot-methods` was introduced in JDK 21+ and prints an instant terminal
     *  table of the top CPU-consuming methods without needing a GUI!)
     *
     * =========================================================================
     * ✅ HOW WE FIX IT (3 PRODUCTION FIXES)
     * =========================================================================
     *
     * 1. Eliminate Nested Quantifiers / Use Atomic Groups or Possessive Quantifiers:
     *    Change `^(a+)+$` to `^a+$` (or use possessive quantifiers `^a++$` so the regex
     *    engine never backtracks on failure).
     *
     * 2. Enforce Input Length Caps Before Regex Evaluation:
     *    Always validate `if (input.length() > MAX_LEN) throw new IllegalArgumentException();`
     *    before passing untrusted user input to `Pattern.matcher()`.
     *
     * 3. Use Linear-Time Regex Engines for Untrusted Input:
     *    For user-supplied patterns or untrusted text, use Google's `RE2/J` library,
     *    which uses Thompson NFA automata and guarantees O(n) linear execution time.
     */
}
