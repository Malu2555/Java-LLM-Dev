import java.util.HashMap;
import java.util.Map;

public class MemoryLeakPractise{
    //1.GC ROOT ANCHOR:,Because this Map is 'Static';It lives on the class metadata-it belongs to the class
    // and acts as GC root.Anything inside it can never be garbage collected.
    private static final Map<UserSessionKey, byte[]> SESSION_CACHE = new HashMap<>();// key=session,value=bytes=stored size

    //1MB payload per entry
    private static final int ONE_MEGABYTE = 1024 * 1024;

    public static void main(String[]args) throws InterruptedException{
        System.out.println("🧠 Starting MemoryLeakPractise on PID: " + ProcessHandle.current().pid());
        System.out.println("Simulating repeated Cache updates for the same user ID...\n");

        int iteration = 0;
        while(true) {
            iteration++;
            //BUG: We expect put to overwrite the previous 1MB entry for user 42
            // because UserSessionKey forgort to overwrite "equals()" and "hashcode()",
            // HashMap treats every new UserSessionKey(user 42) as a brand new key.-it creates new keys per entry
            // which wrong

            UserSessionKey key = new UserSessionKey("user-42");
            byte[] payload = new byte[ONE_MEGABYTE];
            SESSION_CACHE.put(key, payload);

            if (iteration % 10 == 0) {
                long usedMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / ONE_MEGABYTE;
                System.out.printf("Iteration %d | Map Size: %d entries | Heap Used: ~%d MB%n",
                    iteration, SESSION_CACHE.size(), usedMb);

            }
            // Slight pauses so you are able to run cli diagnostic tools like jcmd
            // before the jvm crashes with the OutOfMemoryError
            Thread.sleep(50);

        }


    }
    /**
     * THE LEAK CULPRIT
     * Inherits Object.hashcode()(memory address based) and Object.equals().(==)
     * Two instances with the exact same userId are never considered equal!
     */
    static class UserSessionKey {
        private final String userId;
        UserSessionKey(String userId) {
            this.userId = userId;
        }
        // MISSING: @Override public boolean equals(Object o) { ... }
        // MISSING: @Override public int hashCode() { ... }

    }

}
