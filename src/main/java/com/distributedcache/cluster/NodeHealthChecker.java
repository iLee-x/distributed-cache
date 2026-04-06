package com.distributedcache.cluster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Periodically pings all cluster peers via /actuator/health.
 * On failure: removes the node from the hash ring (stops routing to it).
 * On recovery: re-adds the node to the hash ring.
 *
 * Self-node is never probed — it is always assumed healthy.
 */
@Service
public class NodeHealthChecker {

    private static final Logger log = LoggerFactory.getLogger(NodeHealthChecker.class);

    private final List<Node> allNodes;
    private final ConsistentHashRing ring;
    private final Node selfNode;
    private final RestTemplate restTemplate;

    /** IDs of nodes currently considered down. */
    private final Set<String> downNodes = ConcurrentHashMap.newKeySet();

    public NodeHealthChecker(List<Node> allNodes, ConsistentHashRing ring,
                             Node selfNode, RestTemplate restTemplate) {
        this.allNodes = allNodes;
        this.ring = ring;
        this.selfNode = selfNode;
        this.restTemplate = restTemplate;
    }

    @Scheduled(fixedDelayString = "${cluster.health-check-interval-ms:10000}")
    public void checkAll() {
        for (Node node : allNodes) {
            if (node.getId().equals(selfNode.getId())) continue;

            boolean healthy = ping(node);
            boolean wasDown = downNodes.contains(node.getId());

            if (!healthy && !wasDown) {
                downNodes.add(node.getId());
                ring.removeNode(node);
                log.warn("Node {} is DOWN — removed from hash ring", node.getId());
            } else if (healthy && wasDown) {
                downNodes.remove(node.getId());
                ring.addNode(node);
                log.info("Node {} recovered — re-added to hash ring", node.getId());
            }
        }
    }

    /** Returns true if the node is healthy (or is self). */
    public boolean isHealthy(String nodeId) {
        return nodeId.equals(selfNode.getId()) || !downNodes.contains(nodeId);
    }

    /** Returns a snapshot of currently down node IDs for admin visibility. */
    public Set<String> getDownNodes() {
        return Set.copyOf(downNodes);
    }

    private boolean ping(Node node) {
        try {
            ResponseEntity<String> resp = restTemplate.getForEntity(
                    node.getBaseUrl() + "/actuator/health", String.class);
            return resp.getStatusCode().is2xxSuccessful();
        } catch (Exception e) {
            log.debug("Health ping to {} failed: {}", node.getId(), e.getMessage());
            return false;
        }
    }
}
