package com.distributedcache.replication;

import com.distributedcache.cluster.ClusterManager;
import com.distributedcache.cluster.Node;
import com.distributedcache.core.CacheEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Leader-follower replication with write-through strategy.
 *
 * When a node is the owner (leader) for a key:
 *   1. Write locally first.
 *   2. Asynchronously replicate to replica nodes.
 *
 * Replicas accept writes via /internal/replicate endpoint.
 */
@Service
public class ReplicationService {

    private static final Logger log = LoggerFactory.getLogger(ReplicationService.class);

    private final ClusterManager clusterManager;

    public ReplicationService(ClusterManager clusterManager) {
        this.clusterManager = clusterManager;
    }

    @Async("replicationExecutor")
    public CompletableFuture<Void> replicatePut(String key, CacheEntry entry) {
        List<Node> replicas = clusterManager.getReplicaTargets(key);
        if (replicas.isEmpty()) return CompletableFuture.completedFuture(null);
        log.debug("Replicating PUT key={} to {} replica(s)", key, replicas.size());
        for (Node replica : replicas) {
            clusterManager.replicatePut(replica, key, entry);
        }
        return CompletableFuture.completedFuture(null);
    }

    @Async("replicationExecutor")
    public CompletableFuture<Void> replicateDelete(String key) {
        List<Node> replicas = clusterManager.getReplicaTargets(key);
        if (replicas.isEmpty()) return CompletableFuture.completedFuture(null);
        log.debug("Replicating DELETE key={} to {} replica(s)", key, replicas.size());
        for (Node replica : replicas) {
            clusterManager.replicateDelete(replica, key);
        }
        return CompletableFuture.completedFuture(null);
    }
}
