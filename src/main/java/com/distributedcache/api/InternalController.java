package com.distributedcache.api;

import com.distributedcache.core.CacheEntry;
import com.distributedcache.core.LRUCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Internal endpoints for node-to-node communication only.
 * Not intended for external clients.
 *
 * /internal/cache/{key}     — direct read/write (used when proxying)
 * /internal/replicate       — accept replicated writes from the leader
 * /internal/replicate/{key} — accept replicated deletes
 */
@RestController
@RequestMapping("/internal")
public class InternalController {

    private static final Logger log = LoggerFactory.getLogger(InternalController.class);

    private final LRUCache lruCache;

    public InternalController(LRUCache lruCache) {
        this.lruCache = lruCache;
    }

    // ---- Direct-access endpoints (proxy forwarding) ----

    @GetMapping("/cache/{key}")
    public ResponseEntity<Map<String, Object>> directGet(@PathVariable String key) {
        CacheEntry entry = lruCache.getEntry(key);
        if (entry == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(Map.of(
                "value", entry.getValue(),
                "ttlRemainingSeconds", entry.getRemainingTtlSeconds()
        ));
    }

    @PutMapping("/cache/{key}")
    public ResponseEntity<Void> directPut(@PathVariable String key, @RequestBody Map<String, Object> body) {
        String value = (String) body.get("value");
        long ttl = body.get("ttlSeconds") instanceof Number n ? n.longValue() : 3600L;
        lruCache.put(key, value, ttl);
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/cache/{key}")
    public ResponseEntity<Void> directDelete(@PathVariable String key) {
        lruCache.remove(key);
        return ResponseEntity.ok().build();
    }

    // ---- Replication endpoints ----

    @PostMapping("/replicate")
    public ResponseEntity<Void> acceptReplication(@RequestBody ReplicationRequest req) {
        log.debug("Received replication PUT for key={}", req.getKey());
        if (req.getEntry() != null && !req.getEntry().isExpired()) {
            lruCache.putEntry(req.getKey(), req.getEntry());
        }
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/replicate/{key}")
    public ResponseEntity<Void> acceptDeleteReplication(@PathVariable String key) {
        log.debug("Received replication DELETE for key={}", key);
        lruCache.remove(key);
        return ResponseEntity.ok().build();
    }

    public static class ReplicationRequest {
        private String key;
        private CacheEntry entry;

        public String getKey() { return key; }
        public void setKey(String key) { this.key = key; }

        public CacheEntry getEntry() { return entry; }
        public void setEntry(CacheEntry entry) { this.entry = entry; }
    }
}
