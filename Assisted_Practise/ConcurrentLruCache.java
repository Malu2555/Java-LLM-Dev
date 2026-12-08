import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * Thread-safe LRU (Least Recently Used) Cache implementation.
 *
 * DESIGN OVERVIEW:
 * ================
 * This cache combines two data structures for optimal performance:
 *
 * 1. ConcurrentHashMap<K, Node<K,V>> - provides O(1) average-case lookups.
 *    The map stores key -> Node references. We use ConcurrentHashMap because
 *    it allows concurrent reads without locking, and its computeIfAbsent
 *    method gives us atomic "check-then-act" semantics for the mapping function.
 *
 * 2. Custom Doubly-Linked List with sentinel nodes - tracks access recency.
 *    - head sentinel: most recently used (MRU) items are inserted AFTER head
 *    - tail sentinel: least recently used (LRU) items are BEFORE tail
 *    - On get/put: accessed node moves to MRU position (after head)
 *    - On eviction: remove node before tail (LRU)
 *
 * CONCURRENCY STRATEGY:
 * =====================
 * - Map operations (get, put, computeIfAbsent) use ConcurrentHashMap's
 *   built-in thread-safety for the key->node mapping.
 * - List pointer mutations (link/unlink nodes) are protected by a single
 *   ReentrantLock. This is a coarse-grained lock but list operations are
 *   O(1) and extremely fast, so contention is minimal.
 * - Alternative: StampedLock could allow optimistic reads, but for an LRU
 *   where every get mutates the list (move-to-front), optimistic reads
 *   rarely succeed. ReentrantLock is simpler and performs well.
 *
 * WHY NOT LinkedHashMap?
 * ======================
 * LinkedHashMap is not thread-safe. Synchronizing it would serialize all
 * operations. Our design allows concurrent map lookups while only locking
 * for the brief list pointer updates.
 *
 * ACCEPTANCE CRITERIA (from spec):
 * ================================
 * - 50 threads, 100,000 random get/put operations
 * - Capacity = 100
 * - No NullPointerException
 * - No corrupted doubly-linked list cycles
 * - map.size() never exceeds 100
 * - map.size() always equals exact count of nodes in linked list
 */
public class ConcurrentLruCache<K, V> {

    // ============================================================
    // NODE CLASS - Doubly-linked list node
    // ============================================================
    /**
     * Node in the doubly-linked list.
     * Package-private so only the cache can manipulate pointers.
     * The key is stored to facilitate eviction (we need the key to
     * remove the entry from the map when evicting the LRU node).
     */
    private static final class Node<K, V> {
        final K key;           // Immutable key - needed for map removal on eviction
        V value;               // Mutable value - can be updated in place
        Node<K, V> prev;       // Previous node in recency list
        Node<K, V> next;       // Next node in recency list

        Node(K key, V value) {
            this.key = key;
            this.value = value;
        }
    }

    // ============================================================
    // FIELDS
    // ============================================================
    private final int capacity;                              // Fixed max size (> 0)
    private final ConcurrentHashMap<K, Node<K, V>> map;      // Key -> Node, thread-safe lookups
    private final ReentrantLock listLock;                    // Protects list pointer mutations
    private final Node<K, V> head;                           // Sentinel: MRU side (after head)
    private final Node<K, V> tail;                           // Sentinel: LRU side (before tail)

    // ============================================================
    // CONSTRUCTOR
    // ============================================================
    /**
     * Creates an LRU cache with the given capacity.
     *
     * @param capacity maximum number of entries (must be > 0)
     * @throws IllegalArgumentException if capacity <= 0
     */
    public ConcurrentLruCache(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Capacity must be > 0, got: " + capacity);
        }
        this.capacity = capacity;
        this.map = new ConcurrentHashMap<>(capacity * 2); // Pre-size to avoid resizing
        this.listLock = new ReentrantLock();

        // Initialize sentinel nodes - they never hold real data
        // head <-> tail initially (empty list)
        this.head = new Node<>(null, null);
        this.tail = new Node<>(null, null);
        head.next = tail;
        tail.prev = head;
    }

    // ============================================================
    // LIST HELPER METHODS (all require listLock held)
    // ============================================================

    /**
     * Links a node at the MRU position (immediately after head).
     * This makes the node the most recently used.
     *
     * List state before: head <-> oldFirst <-> ... <-> tail
     * List state after:  head <-> node <-> oldFirst <-> ... <-> tail
     *
     * @param node the node to link (must not be in the list already)
     */
    private void linkAtHead(Node<K, V> node) {
        // listLock must be held by caller
        Node<K, V> oldFirst = head.next;

        node.prev = head;
        node.next = oldFirst;
        head.next = node;
        oldFirst.prev = node;
    }

    /**
     * Unlinks a node from the doubly-linked list.
     * Does NOT remove from map - caller must handle map removal.
     *
     * List state before: ... <-> prev <-> node <-> next <-> ...
     * List state after:  ... <-> prev <-> next <-> ...
     *
     * @param node the node to unlink
     */
    private void unlink(Node<K, V> node) {
        // listLock must be held by caller
        Node<K, V> prev = node.prev;
        Node<K, V> next = node.next;

        prev.next = next;
        next.prev = prev;

        // Help GC by clearing pointers (optional but good practice)
        node.prev = null;
        node.next = null;
    }

    /**
     * Moves an existing node to the MRU position (after head).
     * Equivalent to unlink + linkAtHead, but more efficient.
     *
     * @param node the node to move (must already be in the list)
     */
    private void moveToHead(Node<K, V> node) {
        // listLock must be held by caller
        // If already at head, nothing to do
        if (head.next == node) {
            return;
        }
        unlink(node);
        linkAtHead(node);
    }

    /**
     * Removes and returns the LRU node (node before tail).
     * Returns null if list is empty (only sentinels).
     *
     * @return the removed LRU node, or null if empty
     */
    private Node<K, V> removeTail() {
        // listLock must be held by caller
        Node<K, V> lru = tail.prev;
        if (lru == head) {
            return null; // Empty list (only sentinels)
        }
        unlink(lru);
        return lru;
    }

    /**
     * Returns the current number of nodes in the list (excluding sentinels).
     * Used for invariant checking in tests.
     *
     * @return count of data nodes in the list
     */
    private int listSize() {
        // listLock must be held by caller
        int count = 0;
        for (Node<K, V> n = head.next; n != tail; n = n.next) {
            count++;
        }
        return count;
    }

    // ============================================================
    // PUBLIC API: get(key)
    // ============================================================
    /**
     * Retrieves the value associated with the key, marking it as recently used.
     *
     * SEMANTICS:
     * - If key exists: returns value, moves node to MRU position.
     * - If key absent: returns null.
     *
     * CONCURRENCY:
     * - Map lookup is lock-free (ConcurrentHashMap.get).
     * - If found, we acquire listLock to move the node to head.
     * - The lock is held only for the brief pointer manipulation.
     *
     * @param key the key to look up
     * @return the associated value, or null if not found
     */
    public V get(K key) {
        if (key == null) {
            throw new NullPointerException("Key cannot be null");
        }

        // Step 1: Lock-free map lookup
        Node<K, V> node = map.get(key);
        if (node == null) {
            return null; // Cache miss
        }

        // Step 2: Cache hit - move to MRU position under lock
        listLock.lock();
        try {
            // Re-check: node might have been evicted between map.get and lock acquisition
            // (unlikely but possible under extreme contention)
            if (map.get(key) == node) {
                moveToHead(node);
            }
        } finally {
            listLock.unlock();
        }

        return node.value;
    }

    // ============================================================
    // PUBLIC API: put(key, value)
    // ============================================================
    /**
     * Inserts or updates a key-value pair, marking it as recently used.
     * If the cache exceeds capacity, evicts the least recently used entry.
     *
     * SEMANTICS:
     * - If key exists: updates value, moves to MRU.
     * - If key absent and size < capacity: adds new node at MRU.
     * - If key absent and size == capacity: evicts LRU, adds new at MRU.
     *
     * CONCURRENCY:
     * - Uses ConcurrentHashMap.compute to atomically check/insert/update.
     * - The compute function runs with the map's internal lock for that key.
     * - List mutations (moveToHead, linkAtHead, removeTail) are done
     *   under listLock, acquired inside the compute function.
     * - This ensures map and list stay consistent.
     *
     * @param key the key (non-null)
     * @param value the value (can be null)
     * @throws NullPointerException if key is null
     */
    public void put(K key, V value) {
        if (key == null) {
            throw new NullPointerException("Key cannot be null");
        }

        // ConcurrentHashMap.compute provides atomic check-then-act for the key.
        // The remapping function receives (key, currentValue) and returns newValue.
        // We use it to either create a new node or update an existing one.
        map.compute(key, (k, existingNode) -> {
            listLock.lock();
            try {
                if (existingNode != null) {
                    // KEY EXISTS: update value and move to MRU
                    existingNode.value = value;
                    moveToHead(existingNode);
                    return existingNode;
                } else {
                    // KEY ABSENT: need to insert new node
                    // Check if we need to evict LRU first
                    if (map.size() >= capacity) {
                        // Evict LRU node
                        Node<K, V> lru = removeTail();
                        if (lru != null) {
                            // Remove from map using the key stored in the node
                            // Use remove(key, value) to avoid race with concurrent put
                            map.remove(lru.key, lru);
                        }
                    }
                    // Create and link new node at MRU
                    Node<K, V> newNode = new Node<>(key, value);
                    linkAtHead(newNode);
                    return newNode;
                }
            } finally {
                listLock.unlock();
            }
        });
    }

    // ============================================================
    // PUBLIC API: computeIfAbsent(key, mappingFunction)
    // ============================================================
    /**
     * If the key is present, returns its value (and marks recently used).
     * If absent, computes value using mappingFunction, inserts it, and returns it.
     * The mappingFunction is guaranteed to execute AT MOST ONCE per key
     * under concurrent access for the same missing key.
     *
     * SEMANTICS:
     * - If key exists: returns existing value, moves to MRU.
     * - If key absent: invokes mappingFunction(key), inserts result, returns it.
     * - If mappingFunction returns null: no entry is inserted, returns null.
     * - If mappingFunction throws: exception propagates, no entry inserted.
     *
     * CONCURRENCY - THE KEY GUARANTEE:
     * ================================
     * ConcurrentHashMap.computeIfAbsent guarantees that the mapping function
     * is executed at most once per key, even under concurrent calls for the
     * same missing key. Other threads calling computeIfAbsent for the same
     * key will block until the first computation completes, then receive
     * the computed value.
     *
     * IMPLEMENTATION:
     * - We delegate to map.computeIfAbsent which handles the "at most once"
     *   guarantee for the mapping function.
     * - The remapping function (inside computeIfAbsent) creates the node,
     *   handles eviction if needed, and links at head - all under listLock.
     *
     * @param key the key (non-null)
     * @param mappingFunction function to compute value if absent (non-null)
     * @return the value associated with the key, or null if mappingFunction returned null
     * @throws NullPointerException if key or mappingFunction is null
     */
    public V computeIfAbsent(K key, Function<? super K, ? extends V> mappingFunction) {
        if (key == null) {
            throw new NullPointerException("Key cannot be null");
        }
        if (mappingFunction == null) {
            throw new NullPointerException("Mapping function cannot be null");
        }

        // ConcurrentHashMap.computeIfAbsent guarantees the mapping function
        // runs at most once per key. We provide a remapping function that:
        // 1. Computes the value (via mappingFunction)
        // 2. Handles eviction if at capacity
        // 3. Creates and links the new node
        // All under listLock for list consistency.
        // 
        // The map stores Node<K,V> but we need to return V. We use a two-step:
        // computeIfAbsent returns the Node, then we extract the value.
        Node<K, V> node = map.computeIfAbsent(key, k -> {
            // This lambda runs at most once per key (CHM guarantee)
            V computedValue = mappingFunction.apply(k);
            if (computedValue == null) {
                return null; // Don't insert if mapping returns null
            }

            listLock.lock();
            try {
                // Double-check: another thread might have inserted while we
                // were computing (though computeIfAbsent should prevent this
                // for the SAME key, a different key could have filled capacity)
                if (map.size() >= capacity) {
                    Node<K, V> lru = removeTail();
                    if (lru != null) {
                        map.remove(lru.key, lru);
                    }
                }
                Node<K, V> newNode = new Node<>(key, computedValue);
                linkAtHead(newNode);
                return newNode;
            } finally {
                listLock.unlock();
            }
        });
        
        // node can be null if mappingFunction returned null
        return (node == null) ? null : node.value;
    }

    // ============================================================
    // UTILITY / INSPECTION METHODS (for testing/debugging)
    // ============================================================

    /**
     * Returns the current number of entries in the cache.
     * Thread-safe: ConcurrentHashMap.size() is thread-safe.
     *
     * @return current size
     */
    public int size() {
        return map.size();
    }

    /**
     * Returns the cache capacity.
     *
     * @return capacity
     */
    public int capacity() {
        return capacity;
    }

    /**
     * Checks if the cache is empty.
     *
     * @return true if size == 0
     */
    public boolean isEmpty() {
        return map.isEmpty();
    }

    /**
     * Clears all entries from the cache.
     * Acquires listLock to reset the list to empty state.
     */
    public void clear() {
        listLock.lock();
        try {
            map.clear();
            // Reset list to just sentinels
            head.next = tail;
            tail.prev = head;
        } finally {
            listLock.unlock();
        }
    }

    /**
     * Validates internal invariants (for testing).
     * Checks: map size == list node count, no cycles, all map nodes in list.
     *
     * @return true if all invariants hold
     */
    public boolean validateInvariants() {
        listLock.lock();
        try {
            // Invariant 1: map size equals list node count
            if (map.size() != listSize()) {
                System.err.println("Invariant violation: map.size()=" + map.size() + " != listSize()=" + listSize());
                return false;
            }

            // Invariant 2: every node in map is reachable from list
            for (Node<K, V> node : map.values()) {
                // Check node is in list by traversing from head
                boolean found = false;
                for (Node<K, V> n = head.next; n != tail; n = n.next) {
                    if (n == node) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    System.err.println("Invariant violation: node in map not in list: " + node.key);
                    return false;
                }
            }

            // Invariant 3: no cycles (listSize would infinite loop, but we check)
            // Traverse and count, ensure we hit tail
            int count = 0;
            for (Node<K, V> n = head.next; n != tail; n = n.next) {
                count++;
                if (count > capacity) {
                    System.err.println("Invariant violation: possible cycle detected");
                    return false;
                }
            }

            // Invariant 4: size never exceeds capacity
            if (map.size() > capacity) {
                System.err.println("Invariant violation: size " + map.size() + " > capacity " + capacity);
                return false;
            }

            return true;
        } finally {
            listLock.unlock();
        }
    }
}