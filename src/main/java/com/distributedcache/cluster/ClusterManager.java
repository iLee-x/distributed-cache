package com.distributedcache.cluster;

import com.distributedcache.config.ClusterProperties;
import com.distributedcache.core.CacheEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Routes cache operations to the correct node based on the consistent hash ring.
 * If this node is the owner of a key, operates locally.
 * Otherwise, proxies the request to the owner node.
 *
 * Proxy calls are protected by a per-node CircuitBreaker.
 * Read operations can be load-balanced across the owner + healthy replicas.
 */
@Service
public class ClusterManager {

    private static final Logger log = LoggerFactory.getLogger(ClusterManager.class);

    private final ConsistentHashRing ring;
    private final Node selfNode;
    private final RestTemplate restTemplate;
    private final ClusterProperties clusterProperties;
    private final CircuitBreaker circuitBreaker;
    private final NodeHealthChecker healthChecker;

    public ClusterManager(ConsistentHashRing ring, Node selfNode,
                          RestTemplate restTemplate, ClusterProperties clusterProperties,
                          CircuitBreaker circuitBreaker, NodeHealthChecker healthChecker) {
        this.ring = ring;
        this.selfNode = selfNode;
        this.restTemplate = restTemplate;
        this.clusterProperties = clusterProperties;
        this.circuitBreaker = circuitBreaker;
        this.healthChecker = healthChecker;
    }

    public boolean isSelf(Node node) {
        return selfNode.getId().equals(node.getId());
    }

    public Node getOwner(String key) {
        return ring.getOwner(key);
    }

    /** Returns replica nodes excluding the owner, for write-through replication. */
    public List<Node> getReplicaTargets(String key) {
        int total = clusterProperties.getReplicationFactor() + 1;
        List<Node> nodes = ring.getReplicaNodes(key, total);
        return nodes.size() > 1 ? nodes.subList(1, nodes.size()) : List.of();
    }

    /**
     * Returns all healthy nodes that hold a copy of this key (owner + replicas).
     * Used to load-balance reads across replicas.
     */
    public List<Node> getHealthyReadCandidates(String key) {
        int total = clusterProperties.getReplicationFactor() + 1;
        return ring.getReplicaNodes(key, total).stream()
                .filter(n -> healthChecker.isHealthy(n.getId())
                        && circuitBreaker.isCallAllowed(n.getId()))
                .collect(Collectors.toList());
    }

    public Node getSelfNode() { return selfNode; }

    // ---- Proxy methods (circuit-breaker protected) ----

    @SuppressWarnings("unchecked")
    public Optional<String> proxyGet(Node target, String key) {
        if (!circuitBreaker.isCallAllowed(target.getId())) {
            log.warn("Circuit OPEN — skipping GET proxy to {}", target.getId());
            return Optional.empty();
        }
        try {
            ResponseEntity<Map> resp = restTemplate.getForEntity(
                    target.getBaseUrl() + "/internal/cache/" + key, Map.class);
            if (resp.getStatusCode() == HttpStatus.OK && resp.getBody() != null) {
                Object val = resp.getBody().get("value");
                circuitBreaker.recordSuccess(target.getId());
                return val != null ? Optional.of(val.toString()) : Optional.empty();
            }
            circuitBreaker.recordSuccess(target.getId()); // reachable = not a network failure
            return Optional.empty();
        } catch (Exception e) {
            log.warn("Proxy GET to {} failed: {}", target, e.getMessage());
            circuitBreaker.recordFailure(target.getId());
            return Optional.empty();
        }
    }

    public boolean proxyPut(Node target, String key, String value, long ttlSeconds) {
        if (!circuitBreaker.isCallAllowed(target.getId())) {
            log.warn("Circuit OPEN — skipping PUT proxy to {}", target.getId());
            return false;
        }
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            Map<String, Object> body = Map.of("value", value, "ttlSeconds", ttlSeconds);
            ResponseEntity<Void> resp = restTemplate.exchange(
                    target.getBaseUrl() + "/internal/cache/" + key,
                    HttpMethod.PUT, new HttpEntity<>(body, headers), Void.class);
            boolean ok = resp.getStatusCode().is2xxSuccessful();
            if (ok) circuitBreaker.recordSuccess(target.getId());
            else circuitBreaker.recordFailure(target.getId());
            return ok;
        } catch (Exception e) {
            log.warn("Proxy PUT to {} failed: {}", target, e.getMessage());
            circuitBreaker.recordFailure(target.getId());
            return false;
        }
    }

    public boolean proxyDelete(Node target, String key) {
        if (!circuitBreaker.isCallAllowed(target.getId())) {
            log.warn("Circuit OPEN — skipping DELETE proxy to {}", target.getId());
            return false;
        }
        try {
            restTemplate.delete(target.getBaseUrl() + "/internal/cache/" + key);
            circuitBreaker.recordSuccess(target.getId());
            return true;
        } catch (Exception e) {
            log.warn("Proxy DELETE to {} failed: {}", target, e.getMessage());
            circuitBreaker.recordFailure(target.getId());
            return false;
        }
    }

    public void replicatePut(Node target, String key, CacheEntry entry) {
        if (!circuitBreaker.isCallAllowed(target.getId())) {
            log.warn("Circuit OPEN — skipping replication PUT to {}", target.getId());
            return;
        }
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            Map<String, Object> body = Map.of("key", key, "entry", entry);
            restTemplate.postForEntity(
                    target.getBaseUrl() + "/internal/replicate",
                    new HttpEntity<>(body, headers), Void.class);
            circuitBreaker.recordSuccess(target.getId());
        } catch (Exception e) {
            log.warn("Replication PUT to {} failed for key {}: {}", target, key, e.getMessage());
            circuitBreaker.recordFailure(target.getId());
        }
    }

    public void replicateDelete(Node target, String key) {
        if (!circuitBreaker.isCallAllowed(target.getId())) {
            log.warn("Circuit OPEN — skipping replication DELETE to {}", target.getId());
            return;
        }
        try {
            restTemplate.delete(target.getBaseUrl() + "/internal/replicate/" + key);
            circuitBreaker.recordSuccess(target.getId());
        } catch (Exception e) {
            log.warn("Replication DELETE to {} failed for key {}: {}", target, key, e.getMessage());
            circuitBreaker.recordFailure(target.getId());
        }
    }
}
