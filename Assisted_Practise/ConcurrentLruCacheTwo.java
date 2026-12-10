import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

public class ConcurrentLruCacheTwo<K, V> {

    // Doubly linked list node storing key, value, and neighbor pointers
    private static class Node<K, V> {
        K key;
        V value;
        Node<K, V> prev;
        Node<K, V> next;

        Node(K key, V value) {
            this.key = key;
            this.value = value;
        }
    }

    private final int capacity;
    private final ConcurrentHashMap<K, Node<K, V>> cache;
    private final ReentrantLock lock = new ReentrantLock();

    // Sentinel (dummy) head and tail nodes to avoid null checks during inserts/removals
    private final Node<K, V> head;
    private final Node<K, V> tail;

    public ConcurrentLruCacheTwo(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Capacity must be greater than 0");
        }
        this.capacity = capacity;
        this.cache = new ConcurrentHashMap<>(capacity);

        // Initialize dummy head (most recently used side) and tail (least recently used side)
        this.head = new Node<>(null, null);
        this.tail = new Node<>(null, null);
        head.next = tail;
        tail.prev = head;
    }

    /**
     * Retrieves a value by key and marks its node as most recently used.
     */
    public V get(K key) {
        Node<K, V> node = cache.get(key);
        if (node == null) {
            return null;
        }

        // Lock is required because moving the node mutates shared linked-list pointers
        lock.lock();
        try {
            // Re-verify node is still in the map in case another thread evicted it before we acquired the lock
            if (cache.get(key) != node) {
                return null;
            }
            moveToHead(node);
            return node.value;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Inserts or updates a key-value pair and evicts the least recently used item if over capacity.
     */
    public void put(K key, V value) {
        if (key == null || value == null) {
            throw new IllegalArgumentException("Keys and values cannot be null");
        }

        lock.lock();
        try {
            Node<K, V> existingNode = cache.get(key);

            if (existingNode != null) {
                // Key already exists: update value and move to front
                existingNode.value = value;
                moveToHead(existingNode);
            } else {
                // Key is new: create node, add to map and front of list
                Node<K, V> newNode = new Node<>(key, value);
                cache.put(key, newNode);
                addToHead(newNode);

                // Evict least recently used item if capacity is exceeded
                if (cache.size() > capacity) {
                    Node<K, V> lruNode = popTail();
                    if (lruNode != null) {
                        cache.remove(lruNode.key);
                    }
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Removes a specific key from both the map and the doubly linked list.
     */
    public V remove(K key) {
        lock.lock();
        try {
            Node<K, V> node = cache.remove(key);
            if (node != null) {
                removeNode(node);
                return node.value;
            }
            return null;
        } finally {
            lock.unlock();
        }
    }

    public int size() {
        return cache.size();
    }

    // --- Doubly Linked List Helper Methods (always called while holding lock) ---

    // Inserts a node right after the dummy head
    private void addToHead(Node<K, V> node) {
        node.prev = head;
        node.next = head.next;
        head.next.prev = node;
        head.next = node;
    }

    // Unlinks an existing node from its current position in the list
    private void removeNode(Node<K, V> node) {
        node.prev.next = node.next;
        node.next.prev = node.prev;
        node.prev = null; // Help garbage collection
        node.next = null;
    }

    // Moves an existing node to the front (most recently used)
    private void moveToHead(Node<K, V> node) {
        removeNode(node);
        addToHead(node);
    }

    // Removes and returns the node right before the dummy tail (least recently used)
    private Node<K, V> popTail() {
        Node<K, V> lru = tail.prev;
        if (lru == head) {
            return null; // List is empty
        }
        removeNode(lru);
        return lru;
    }

    // Quick usage example
    public static void main(String[] args) {
        ConcurrentLruCacheTwo<Integer, String> lru = new ConcurrentLruCacheTwo<>(2);
        lru.put(1, "A");
        lru.put(2, "B");
        System.out.println(lru.get(1)); // Outputs "A" (1 becomes most recently used)
        lru.put(3, "C");                // Evicts key 2
        System.out.println(lru.get(2)); // Outputs "null"
        System.out.println(lru.get(3)); // Outputs "C"
    }
}
