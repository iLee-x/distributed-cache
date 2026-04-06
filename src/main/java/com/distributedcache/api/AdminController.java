package com.distributedcache.api;

import com.distributedcache.cluster.CircuitBreaker;
import com.distributedcache.cluster.ClusterManager;
import com.distributedcache.cluster.ConsistentHashRing;
import com.distributedcache.cluster.Node;
import com.distributedcache.cluster.NodeHealthChecker;
import com.distributedcache.config.CacheProperties;
import com.distributedcache.config.ClusterProperties;
import com.distributedcache.core.LRUCache;
import com.distributedcache.persistence.PersistenceService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Admin / observability endpoints.
 *
 * GET  /admin/stats          — cache stats
 * GET  /admin/cluster        — cluster topology
 * GET  /admin/key-info/{key} — owner + replicas for a key
 * POST /admin/flush          — clear local cache
 * POST /admin/snapshot       — trigger immediate persistence
 */
@RestController
@RequestMapping("/admin")
public class AdminController {

    private final LRUCache lruCache;
    private final ClusterManager clusterManager;
    private final ConsistentHashRing ring;
    private final ClusterProperties clusterProperties;
    private final CacheProperties cacheProperties;
    private final PersistenceService persistenceService;
    private final List<Node> clusterNodes;
    private final NodeHealthChecker healthChecker;
    private final CircuitBreaker circuitBreaker;

    public AdminController(LRUCache lruCache, ClusterManager clusterManager,
                           ConsistentHashRing ring, ClusterProperties clusterProperties,
                           CacheProperties cacheProperties, PersistenceService persistenceService,
                           List<Node> clusterNodes, NodeHealthChecker healthChecker,
                           CircuitBreaker circuitBreaker) {
        this.lruCache = lruCache;
        this.clusterManager = clusterManager;
        this.ring = ring;
        this.clusterProperties = clusterProperties;
        this.cacheProperties = cacheProperties;
        this.persistenceService = persistenceService;
        this.clusterNodes = clusterNodes;
        this.healthChecker = healthChecker;
        this.circuitBreaker = circuitBreaker;
    }

    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> stats() {
        return ResponseEntity.ok(Map.of(
                "nodeId", clusterManager.getSelfNode().getId(),
                "cacheSize", lruCache.size(),
                "cacheCapacity", lruCache.getMaxSize(),
                "usagePercent", lruCache.getMaxSize() > 0
                        ? (double) lruCache.size() / lruCache.getMaxSize() * 100 : 0,
                "defaultTtlSeconds", cacheProperties.getDefaultTtlSeconds(),
                "persistenceEnabled", cacheProperties.getPersistence().isEnabled()
        ));
    }

    @GetMapping("/cluster")
    public ResponseEntity<Map<String, Object>> cluster() {
        Node self = clusterManager.getSelfNode();
        return ResponseEntity.ok(Map.of(
                "selfNode", Map.of("id", self.getId(), "host", self.getHost(), "port", self.getPort()),
                "totalNodes", clusterNodes.size(),
                "replicationFactor", clusterProperties.getReplicationFactor(),
                "virtualNodesPerNode", clusterProperties.getVirtualNodes(),
                "downNodes", healthChecker.getDownNodes(),
                "nodes", clusterNodes.stream()
                        .map(n -> Map.of(
                                "id", n.getId(),
                                "host", n.getHost(),
                                "port", n.getPort(),
                                "healthy", healthChecker.isHealthy(n.getId()),
                                "circuit", circuitBreaker.getState(n.getId()).name()))
                        .toList()
        ));
    }

    @GetMapping("/key-info/{key}")
    public ResponseEntity<Map<String, Object>> keyInfo(@PathVariable String key) {
        Node owner = ring.getOwner(key);
        List<Node> replicas = clusterManager.getReplicaTargets(key);
        return ResponseEntity.ok(Map.of(
                "key", key,
                "owner", Map.of("id", owner.getId(), "host", owner.getHost(), "port", owner.getPort()),
                "replicas", replicas.stream()
                        .map(n -> Map.of("id", n.getId(), "host", n.getHost(), "port", n.getPort()))
                        .toList(),
                "isLocal", clusterManager.isSelf(owner)
        ));
    }

    @PostMapping("/flush")
    public ResponseEntity<Map<String, Object>> flush() {
        int sizeBefore = lruCache.size();
        lruCache.clear();
        return ResponseEntity.ok(Map.of("status", "flushed", "entriesRemoved", sizeBefore));
    }

    @PostMapping("/snapshot")
    public ResponseEntity<Map<String, Object>> snapshot() {
        persistenceService.saveToDisk();
        return ResponseEntity.ok(Map.of("status", "snapshot saved", "entries", lruCache.size()));
    }
}
