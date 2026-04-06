package com.distributedcache.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Thread-safe LRU cache with TTL support.
 * Uses LinkedHashMap in access-order mode for O(1) LRU eviction.
 */
public class LRUCache {

    private static final Logger log = LoggerFactory.getLogger(LRUCache.class);

    private final int maxSize;
    private final LinkedHashMap<String, CacheEntry> store;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    public LRUCache(int maxSize) {
        this.maxSize = maxSize;
        this.store = new LinkedHashMap<>(maxSize, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                boolean evict = size() > maxSize;
                if (evict) log.debug("LRU evicting key: {}", eldest.getKey());
                return evict;
            }
        };
    }

    public Optional<String> get(String key) {
        lock.writeLock().lock();  // write lock: LinkedHashMap.get() mutates access order
        try {
            CacheEntry entry = store.get(key);
            if (entry == null) return Optional.empty();
            if (entry.isExpired()) {
                store.remove(key);
                log.debug("TTL expired, removed key: {}", key);
                return Optional.empty();
            }
            return Optional.of(entry.getValue());
        } finally {
            lock.writeLock().unlock();
        }
    }

    public CacheEntry getEntry(String key) {
        lock.writeLock().lock();
        try {
            CacheEntry entry = store.get(key);
            if (entry == null) return null;
            if (entry.isExpired()) {
                store.remove(key);
                return null;
            }
            return entry;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void put(String key, String value, long ttlSeconds) {
        lock.writeLock().lock();
        try {
            store.put(key, new CacheEntry(value, ttlSeconds));
            log.debug("Put key={}, ttl={}s", key, ttlSeconds);
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void putEntry(String key, CacheEntry entry) {
        lock.writeLock().lock();
        try {
            store.put(key, entry);
        } finally {
            lock.writeLock().unlock();
        }
    }

    public boolean remove(String key) {
        lock.writeLock().lock();
        try {
            return store.remove(key) != null;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** Evicts all expired entries. Called periodically by the scheduler. */
    public int cleanup() {
        lock.writeLock().lock();
        try {
            int removed = 0;
            Iterator<Map.Entry<String, CacheEntry>> it = store.entrySet().iterator();
            while (it.hasNext()) {
                if (it.next().getValue().isExpired()) {
                    it.remove();
                    removed++;
                }
            }
            if (removed > 0) log.info("Cleaned up {} expired entries", removed);
            return removed;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** Returns a snapshot of all non-expired entries for persistence. */
    public Map<String, CacheEntry> snapshot() {
        lock.readLock().lock();
        try {
            Map<String, CacheEntry> snap = new LinkedHashMap<>();
            store.forEach((k, v) -> { if (!v.isExpired()) snap.put(k, v); });
            return snap;
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Loads entries from a persisted snapshot on startup. */
    public void loadSnapshot(Map<String, CacheEntry> snapshot) {
        lock.writeLock().lock();
        try {
            snapshot.forEach((k, v) -> { if (!v.isExpired()) store.put(k, v); });
            log.info("Loaded {} entries from snapshot", store.size());
        } finally {
            lock.writeLock().unlock();
        }
    }

    public int size() {
        lock.readLock().lock();
        try { return store.size(); }
        finally { lock.readLock().unlock(); }
    }

    public int getMaxSize() { return maxSize; }

    public void clear() {
        lock.writeLock().lock();
        try { store.clear(); }
        finally { lock.writeLock().unlock(); }
    }
}
