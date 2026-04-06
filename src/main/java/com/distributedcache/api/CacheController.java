package com.distributedcache.api;

import com.distributedcache.cluster.ClusterManager;
import com.distributedcache.cluster.Node;
import com.distributedcache.config.CacheProperties;
import com.distributedcache.core.CacheEntry;
import com.distributedcache.core.LRUCache;
import com.distributedcache.replication.ReplicationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Public HTTP API for cache operations.
 *
 * GET    /cache/{key}  — retrieve a value
 * PUT    /cache/{key}  — store a value (with optional TTL)
 * DELETE /cache/{key}  — remove a value
 *
 * Routing:
 *   - Compute owner via consistent hash ring.
 *   - If this node is the owner: handle locally + replicate (write-through).
 *   - Otherwise: proxy to the owner.
 */
@RestController
@RequestMapping("/cache")
public class CacheController {

    private static final Logger log = LoggerFactory.getLogger(CacheController.class);

    private final LRUCache lruCache;
    private final ClusterManager clusterManager;
    private final ReplicationService replicationService;
    private final CacheProperties cacheProperties;

    public CacheController(LRUCache lruCache, ClusterManager clusterManager,
                           ReplicationService replicationService, CacheProperties cacheProperties) {
        this.lruCache = lruCache;
        this.clusterManager = clusterManager;
        this.replicationService = replicationService;
        this.cacheProperties = cacheProperties;
    }

    @GetMapping("/{key}")
    public ResponseEntity<Map<String, Object>> get(@PathVariable String key) {
        // Load-balance reads across the owner + healthy replicas
        List<Node> candidates = clusterManager.getHealthyReadCandidates(key);
        if (candidates.isEmpty()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "No healthy nodes available for key", "key", key));
        }
        Node target = candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
        Node owner = clusterManager.getOwner(key);

        if (clusterManager.isSelf(target)) {
            CacheEntry entry = lruCache.getEntry(key);
            if (entry == null) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("error", "Key not found", "key", key));
            }
            return ResponseEntity.ok(Map.of(
                    "key", key,
                    "value", entry.getValue(),
                    "ttlRemainingSeconds", entry.getRemainingTtlSeconds(),
                    "servedBy", clusterManager.getSelfNode().getId()
            ));
        }
        // Proxy to selected replica/owner
        log.debug("Proxying GET key={} to {} (owner={})", key, target.getId(), owner.getId());
        Optional<String> value = clusterManager.proxyGet(target, key);
        if (value.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "Key not found", "key", key, "owner", owner.getId()));
        }
        return ResponseEntity.ok(Map.of(
                "key", key,
                "value", value.get(),
                "owner", owner.getId(),
                "servedBy", clusterManager.getSelfNode().getId()
        ));
    }

    @PutMapping("/{key}")
    public ResponseEntity<Map<String, Object>> put(
            @PathVariable String key,
            @Valid @RequestBody PutRequest body) {

        long ttl = body.getTtlSeconds() != null
                ? body.getTtlSeconds()
                : cacheProperties.getDefaultTtlSeconds();

        Node owner = clusterManager.getOwner(key);
        if (clusterManager.isSelf(owner)) {
            // Write-through: persist locally, then async-replicate
            lruCache.put(key, body.getValue(), ttl);
            CacheEntry entry = lruCache.getEntry(key);
            replicationService.replicatePut(key, entry);
            log.info("PUT key={} ttl={}s owner={}", key, ttl, owner.getId());
            return ResponseEntity.ok(Map.of(
                    "key", key,
                    "ttlSeconds", ttl,
                    "owner", owner.getId(),
                    "status", "stored"
            ));
        }
        // Proxy to owner (owner handles replication)
        log.debug("Proxying PUT key={} to {}", key, owner.getId());
        boolean ok = clusterManager.proxyPut(owner, key, body.getValue(), ttl);
        if (!ok) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", "Failed to reach owner", "owner", owner.getId()));
        }
        return ResponseEntity.ok(Map.of(
                "key", key,
                "ttlSeconds", ttl,
                "owner", owner.getId(),
                "status", "stored"
        ));
    }

    @DeleteMapping("/{key}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable String key) {
        Node owner = clusterManager.getOwner(key);
        if (clusterManager.isSelf(owner)) {
            boolean removed = lruCache.remove(key);
            if (removed) replicationService.replicateDelete(key);
            return ResponseEntity.ok(Map.of("key", key, "status", removed ? "deleted" : "not_found"));
        }
        boolean ok = clusterManager.proxyDelete(owner, key);
        return ResponseEntity.ok(Map.of(
                "key", key, "owner", owner.getId(), "status", ok ? "deleted" : "error"));
    }

    // ---- Request body ----

    public static class PutRequest {
        @NotBlank(message = "value must not be blank")
        private String value;

        @Positive(message = "ttlSeconds must be positive")
        private Long ttlSeconds;

        public String getValue() { return value; }
        public void setValue(String value) { this.value = value; }

        public Long getTtlSeconds() { return ttlSeconds; }
        public void setTtlSeconds(Long ttlSeconds) { this.ttlSeconds = ttlSeconds; }
    }
}
