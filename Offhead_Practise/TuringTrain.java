public Class TuringTrain{
    /**
     * Removes duplicates from a sorted array in place
     * Returns the new logical lengh; the first 'length'elements are unique.
     * Time : 0(n)-Linear  Time,Space: 0(1)-constant space-example 1
     * Part 1: DSA & JAVA CODING
     * The bar is clean, correct, explained code — not LeetCode-hard. What’s scored:
     Correctness on edge cases: empty input, nulls, duplicates, single element.
     Naming: computeDotProduct, not f.
     Complexity narration: say the Big-O and why.
     One alternative: show you can compare approaches.
     Always narrate: “This is O(n) time, O(1) space because… An alternative is… I chose this because…”
     * int-return type,(int[]nums)-array of int named nums
     */

    public static int removeDuplicates(int[] nums) {
        //nums == null-checks if array doesnt exist in memory
        // If it exists,java skips checking the right side and returns 0
        // This prevents NullPointerException-already checked if null exists
        if (nums == null || nums.length == 0) return 0;
        //why 1?because the array is sorted-Very first element at index 0
        //is guaranteed to be unique-int write = 1-Write pointer
        // declares a new int var named write to track the index
        // where  the next unique number should be placed
        int write = 1; // this is the next slot for a unique value-allocation
        for(int read = 1; read < nums.length; read++) { // read pointer
            if ( nums[read] != nums[write -1]){//Uniquiness check
                nums[write++] =nums[read];// overwriting and advancing
            //read pointer scans the array starting at index 1
            // Then loops through the whole length of the array
            // nums[read]-accesses the element currently being inspected
            // by the read pointer.The != not equal operator returns true
            // if two values are different(not duplicate).Write -1-looks
            // one step behind the write pointer,which is the last confirmed
            // unique number,nums[read]-grabs the newly found unique value,
            // nums[write++]-post-increment-java first uses the current value
            // of write and assigns the unique number to nums[write].
            // Immediately after the assignment,java adds 1 write so it is ready
            // for the next unique value.
            }
        }
        return write;// final value of write
        /**
         * Narration:0(n)time,0(1)space.Edge cases:null/empty->0;
         * Single element->1.
         * Alternative:HashSet-0(n)Space but works on unsorted input
         * I chose two-pointer because the input is sorted and its allocation free.
         *
         */
    }
    //Example 2. Frequency ranking with a comparator
    import java.util.*;
    import java.util.stream.*;// tools for processing collections in pipelines
    /**
     * Ranks words by descending frequency;ties broken alphabetically.
     * Time: 0(n + k log k) where k = distinct words. Space: 0(k)
     */
    public static List<String> rankFrequency(List<String> words) {
        //pairs a key(String,the word) with a value(integer,its count)
        map<String,Integer> freq = new HashMap<>();//<> infers <String,Integer> to avoid to type twice
        //for each loop- colon reads in- for each String w in words,do the following
        // w-word to look up,1-if w is not in the map yet,add it with a starting count of 1
        // Integer::sum if w is already in the map,combine the old count and 1 by adding
        // them together.::-Method refernce operator,passes an existing method(Integer.Sum)
        // as an Instruction without executing it immediately.
        for (String w : words) freq.merge(w, 1, Integer::sum);// counting the words
        /**
         * Starting  the stream pipeline-return freq.entrySet().stream()
         * return-Sends the final result back when the pipeline finishes
         * freq.entrySet(): Converts the map into a set of key-value pairs
         * .stream(): turns that set into a Stream- a conveyor belt that lets you
         * sort and transform items step by step.
         */

        return freq.entrySet().stream()
        /**
         * .sorted-arranges the items on the conveyor belt using custom
         * .sorted(Map.Entry.<String, Integer>comparingByValue()-rule 1,sort by their values
         * .reversed()rule 2,flip the default ascending order into descending order so the
         * most frequent word comes first.
         *.thenComparing-rule 3,A tie breaker.If two words have the exact same frequency count.
         * Map.Entry.CompareByKey()-Sorts the tied entries by their keys(the words)in natural
         * alphabetical order(A-Z)
         */
          .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
              .thenComparing(Map.Entry.compareByKey()))
          .map(Map.Entry::getKey)// extracts only the word.
          .toList();//collects everything else remaining on the conveyer belt.
          /**
           * Narration: O(n) to count, O(k log k) to sort.
           * The explicit tie-break (thenComparing) is the detail interviewers
           * notice — deterministic output. Alternative: a PriorityQueue if you only
           * need the top-N (O(n log N), less memory).
           */
    }
    //Phase two: Evaluation Metrics
    /**
     * Know each metric,what it measures,and it's limits.The senior signal
     *is knowing when a metric is the wrong tool
     * Example 1-Precision/Recall/F1
     *All of the above are classification metrics that measure how well a model
     * identifies positive cases,especially on imbalanced datasets.
     * Precision-quality of positive predictions->TP/(TP+FP)-caught
     * The share of predicted positive values that are actually positive.
     *Useful when false positives are costly(eg spam filters)
     * Recall->quantity of positive predictions that were caught->TP/(TP+FN)-when data is heavily TN
     * useful when false negatives are costly(eg medical screening)
     * F1-harmonic mean of precison and recall->2 x(precision x recall)/
     * (precision + recall)
     * So F1 penalizes any extreme gaps between the two
     */
    //example->100 docs retrieved,50 relevant,30 of the 50 relevant
    // Precision=30/50=0.60(of what I returned,how much was right)
    // Recall =30/100=0.30(of what was right,how much i found)
    // f1=2*(0.6*0.3)/(0.6+0.3)
    public static double f1(int tp, int fp, int fn) {// confusion matrix
        double precision = tp == 0 ? 0 : (double) tp / (tp + fp);
        double recall    = tp == 0 ? 0 : (double) tp / (tp + fn);
        return (precision + recall == 0) ? 0 : 2 * precision * recall / (precision + recall);
    // ternary operator (?) which is a shorthand of if-else statements on a single line
    // :->stands for otherwise-one statement has to be true
    // e.g if tp=0 is true return 0 otherwise (:) return (double) tp/(tp+fp)
    // Narration: say,Low recall,moderate precision,the system under-retrieves.
    //I would widen retrieval before tuning ranking.
    }//example 2-> Metric-BLEU-read more on This-not recommended to use as a metric
    //example 3:Pass@k metric

    /** Unbiased pass@k estimator (Chen et al. 2021). */
    public static double passAtK(int n, int c, int k) {
        if (n - c < k) return 1.0;
        double prod = 1.0;
        for (int i = 0; i < k; i++) prod *= (double) (n - c - i) / (n - i);
        return 1.0 - prod;
        /**
         * An Evaluation metric-most commonly used for AI code generation and math
         * reasoning-that measures the probability that atleast one out of k generated
         * attempts passes all unit tests(or arrives at the correct answer)
         * Narration on our example above will be->
         *  “Pass@k fits code generation — you can filter samples with unit tests, so ‘any sample correct’ is the right question.
         * It’s the wrong metric for a single-answer QA task.”
         */
    }
//Phase 3 is manual and keen understanding.Do it on the book
}
