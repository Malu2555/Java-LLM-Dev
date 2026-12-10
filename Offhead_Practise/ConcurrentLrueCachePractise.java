import java.util.concurrent.ConcurrentHashmap;
import java.util.concurrent.locks.Reentrantlock;

public class ConcurrentCachePractise<K,V>{

    //create a doubly linked list to store Keys,values and neighbour pointers(NODE Class)
    private static class Node<K,V>{
        // storage variables(Fields)
        final K key;
              V value;
        //Pointer Fields
              Node<K, V> prev; //previous node in recency
              Node<K, V> next; // next node in recency
        //Inheritance method
              Node(K key,V value) {
                  this.key = key;
                  this.value = value;
              }


    }
    //main class level Fields(variables)
    private final int capacity;// stores the number of ConcurrentHMaps you will use
    private final ConcurrentHashmap<K ,Node<K, V>> cache;
    private  final ReentrantLock = new ReentrantLock(); //smooth pointer manipulation during mutation
    //sentinel head and tail to avoid null checks during inserts and removals
    private final Node<K ,V> head;
    private final Node<K ,V> tail;
    //Constructor for item injection
    public ConcurrentLruCachePractise(int capacity){
        if (capacity <= 0){
            throw new IllegalArgumentException("Capacity must be greater than 0");
        }
        this.capacity = capacity;
        this.cache = new ConcurrentHashmap<>(capacity);
        //Initialize head(most recently used)and tail(least recently used)
        this.head = new Node<> (null,null);//making sure they are empty first(null)
        this.tail = new Node<> (null,null);
        this.next= tail;
        this.prev = head;
    }
    //API method get(key)that retrieves values by a Key and marks the node as recently used
    public V get(k key){
        Node<K ,V> node = cache.get(key);
         if(node == null){
             return null;
         }
    //Lock is needed because moving the nodes (above) mutates shared linked pointers
    lock.lock();
      try{
          //Re-verify if the node is still in the map incase another thread evicted it before we aquired a lock
          if(cache.get(key) != node){
              return null;
          }
          moveToHead(node);
          return node.value;
      } finally {
          lock.unlock();// All this locking is happening on a list-giving an O(1) time complexity
      }
    }
    //API method that inserts or updates a key-value pair(2)and evicts(3)the least recently used item
    //If over capacity happens.(Put method)
    public  void put(K key, V value){
        if(key == null || value == null){
            throw new IllegalArgumentException("Keys and values cannot be null");
        }
        lock.lock();
        try{
            Node<K ,V> existingNode = cache.get(key);
            if(existingNode != null) {
                //key already exists: Update value and move to front
                exisytingNode.value = value;// update value
                moveToHead(existingNode); /// move to front of list
            }else{
                //Key is new,create node and add to map and front of list
                node<K, V> newNode = new Node<>(key, value);// create new node
                cache.put(Key, newNode); //add to map
                move(newNode);// add to front of list
                //evict least recently used item if capacity is exceeded
                if(cache.size() > capacity){
                    Node<K ,V>lruNode = popTail();
                    if (lruNode!= null){//null handled,and key that is not null is removed(when its  least used)
                        cache.remove(lrueNode.key);
                    }
                }
            }
        } finally{
            lock.unlock();// release the lock so other threads can make operations(this is on a list op-time complexity is O(1))
        }
    }
    /**
     * A method that removes a specific key from the map or the doubly linked list
     */
    public V remove(K key){
        lock.lock();
        try{
            Node<K ,V>node = cache.remove(key);
            if (node !=null){
                removeNode(node);
                return node.value = value;
            }
            return null;
        } finally{
            lock.unlock();
        }
    }
    public int size(){
        return size.cache();//method that returns sizes of your concurrentHashmaps
    }yy
    //Define and build the doubly-linked list helper methods
    //1.Inserts a node right after the dummy head
    private void addToHead(Node< K , V> node){
        node.prev = head;// Point the new node's prev back to dummy head
        node.next = head.next;// next node after the dummy head
        node.next.prev = node;// old first node-update the old first node to point back to new node
        head.next = node;// point dummy head forward to new  node

    }
  // Unlinks an existing node from its current position from the list
    private void removeNode(Node<K , V> node){
        node.prev.next = node.next;
        node.next.prev = node.prev;
        node.prev = null; // helps with garbage collection
        node.next = null;
    }
 // Moves an existing node to the front (most recently used)
    private void moveToHead(Node<K , V> node){
        removeNode(node);
        addToHead(node);
    }
 // Removes and returns the node right before the  dummy tail(least recently used)
    private Node<K ,V> popTail(){
        Node<K , V> lru = tail.prev;
         if (lru == null) {
             return null; // list is empty

         }
         removeNode(lru);
         return lru;
    }
}
