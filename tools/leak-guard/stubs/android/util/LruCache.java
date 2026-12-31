package android.util;

import java.util.LinkedHashMap;
import java.util.Map;

/** Minimal JVM stub for {@code android.util.LruCache} used only by {@code MemoryLeakGuardTest}. */
public class LruCache<K, V> {
    private final LinkedHashMap<K, V> map = new LinkedHashMap<>(0, 0.75f, true);
    private final int maxSize;
    private int size;

    public LruCache(int maxSize) {
        this.maxSize = maxSize;
    }

    protected int sizeOf(K key, V value) {
        return 1;
    }

    public synchronized V get(K key) {
        return map.get(key);
    }

    public synchronized V put(K key, V value) {
        V prev = map.put(key, value);
        size += sizeOf(key, value);
        if (prev != null) size -= sizeOf(key, prev);
        trimToSize(maxSize);
        return prev;
    }

    public synchronized V remove(K key) {
        V prev = map.remove(key);
        if (prev != null) size -= sizeOf(key, prev);
        return prev;
    }

    public synchronized void evictAll() {
        trimToSize(-1);
    }

    public synchronized void trimToSize(int max) {
        while (size > max && !map.isEmpty()) {
            Map.Entry<K, V> first = map.entrySet().iterator().next();
            size -= sizeOf(first.getKey(), first.getValue());
            map.remove(first.getKey());
        }
    }
}
