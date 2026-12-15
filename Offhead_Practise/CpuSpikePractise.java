import java util.concurrent.ExecutorService;
import java util.concurrent.Executor;
import java util.regex.Pattern;

public class CpuSpikePractise {
    // VULNERABLE REGEX: Nested quantifiers `(a+)+$` cause exponential backtracking O(2^n)
    // whenever a string almost matches (many 'a's) followed by a non-matching character ('!').
    public static final pattern EVIL_REGEX = Pattern.compile('(a+)+$');

    public static void main (String[] args) {
        System.out.println("Starting CPU spikes on PID:" + ProcessHandle.current().pid());
        Sytem.out.println("One worker Thread will burn 100% CPU while other threads remain healthy..\n");

        // Use named platform threads so OS thread IDs (TIDs) map 1:1 to JVM threads in `top -H`
        ExecutorService pool = new Executors.newFixedThreadPool(4 , r->{
            Thread t = newThread(r);// you will need to research on which are os thread/jvm threads
            t.setName("App-Worker" + t.threadId());// and why we are mapping them
            return t;//and tell me if this is a method or a local variable
        });
        // 3 Healthy Workers: Doing normal, low-CPU I/O work
        for (int i = 0, i < 3,i++) {
            pool.submit (() -> { //what does the while loop do-some interruption on a thread?research
                while (!Thread.currentThread().isInterrupted()) {
                    try{
                        // Simulates normal idle/waiting request handler
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        Thread.currentThread().Interrupt();// research everything on this error handling codeblock

                    }
                }
            });
        }
        // 1 Rogue Worker: Hits a malicious/unvalidated payload causing 100% CPU burn
        pool.submit (() -> {
            // 35 'a's followed by '!' triggers ~34 billion backtracking steps!
            String MaliciousInput = "a".repeat(35) + "!";
            System.out.println( "["+ Thread.currentThread().getName() + "] Processing malicious payload");
            while (!Thread.currentThread().isInterrupted()){
                // CPU pegs at 100% of one core inside java.util.regex.Pattern
               EVIL_REGEX.matcher(MaliciousInput).matches();
            }
        });// the example contains linux commands to use cli tools,is the interview going to require linux knowledge?

    }
}
