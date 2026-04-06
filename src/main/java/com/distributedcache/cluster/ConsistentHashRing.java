package com.distributedcache.cluster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.ConcurrentSkipListMap;

/**
 * Consistent hash ring with virtual nodes for uniform key distribution.
 * Each physical node occupies `virtualNodes` positions on the ring.
 * Key lookup is O(log N) via TreeMap ceiling.
 */
public class ConsistentHashRing {

    private static final Logger log = LoggerFactory.getLogger(ConsistentHashRing.class);

    private final ConcurrentSkipListMap<Long, Node> ring = new ConcurrentSkipListMap<>();
    private final int virtualNodes;

    public ConsistentHashRing(int virtualNodes) {
        this.virtualNodes = virtualNodes;
    }

    public void addNode(Node node) {
        for (int i = 0; i < virtualNodes; i++) {
            ring.put(hash(node.getId() + "#" + i), node);
        }
        log.info("Added node {} with {} virtual nodes", node.getId(), virtualNodes);
    }

    public void removeNode(Node node) {
        for (int i = 0; i < virtualNodes; i++) {
            ring.remove(hash(node.getId() + "#" + i));
        }
        log.info("Removed node {}", node.getId());
    }

    /** Returns the primary (owner) node for a given key. */
    public Node getOwner(String key) {
        if (ring.isEmpty()) throw new IllegalStateException("Hash ring is empty");
        long h = hash(key);
        Map.Entry<Long, Node> entry = ring.ceilingEntry(h);
        if (entry == null) entry = ring.firstEntry();
        return entry.getValue();
    }

    /**
     * Returns `count` distinct physical nodes starting from the key's position.
     * Used to determine replication targets (first is leader, rest are replicas).
     */
    public List<Node> getReplicaNodes(String key, int count) {
        if (ring.isEmpty()) return Collections.emptyList();
        long h = hash(key);
        List<Node> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (Node n : ring.tailMap(h).values()) {
            if (seen.add(n.getId())) result.add(n);
            if (result.size() == count) return result;
        }
        for (Node n : ring.values()) {
            if (seen.add(n.getId())) result.add(n);
            if (result.size() == count) return result;
        }
        return result;
    }

    public boolean isEmpty() { return ring.isEmpty(); }

    public int physicalNodeCount() {
        return (int) ring.values().stream().map(Node::getId).distinct().count();
    }

    private long hash(String key) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(key.getBytes(StandardCharsets.UTF_8));
            long h = 0;
            for (int i = 0; i < 4; i++) h = (h << 8) | (digest[i] & 0xFFL);
            return h & 0xFFFFFFFFL;
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
    }
}
