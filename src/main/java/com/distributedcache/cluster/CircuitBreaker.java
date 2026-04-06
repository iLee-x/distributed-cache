package com.distributedcache.cluster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Simple per-node circuit breaker with three states:
 *
 *   CLOSED    — normal operation; failures are counted.
 *   OPEN      — calls are rejected immediately after FAILURE_THRESHOLD consecutive failures.
 *               Transitions to HALF_OPEN after OPEN_DURATION_MS.
 *   HALF_OPEN — one probe call is allowed. Success → CLOSED; failure → OPEN again.
 */
@Component
public class CircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(CircuitBreaker.class);

    static final int FAILURE_THRESHOLD = 3;
    static final long OPEN_DURATION_MS = 30_000;

    enum State { CLOSED, OPEN, HALF_OPEN }

    static class NodeState {
        final AtomicInteger failures = new AtomicInteger(0);
        final AtomicLong openedAt = new AtomicLong(0);
        volatile State state = State.CLOSED;
    }

    private final ConcurrentHashMap<String, NodeState> states = new ConcurrentHashMap<>();

    private NodeState stateFor(String nodeId) {
        return states.computeIfAbsent(nodeId, id -> new NodeState());
    }

    /** Returns true if a call to this node should be attempted. */
    public boolean isCallAllowed(String nodeId) {
        NodeState s = stateFor(nodeId);
        switch (s.state) {
            case CLOSED:
                return true;
            case OPEN:
                if (System.currentTimeMillis() - s.openedAt.get() > OPEN_DURATION_MS) {
                    s.state = State.HALF_OPEN;
                    log.debug("Circuit HALF_OPEN for node {}", nodeId);
                    return true; // allow one probe
                }
                return false;
            case HALF_OPEN:
                return true;
            default:
                return true;
        }
    }

    /** Call after a successful proxy/replication to a node. */
    public void recordSuccess(String nodeId) {
        NodeState s = stateFor(nodeId);
        if (s.state != State.CLOSED) {
            log.info("Circuit CLOSED for node {} after successful call", nodeId);
        }
        s.state = State.CLOSED;
        s.failures.set(0);
    }

    /** Call after a failed proxy/replication to a node. */
    public void recordFailure(String nodeId) {
        NodeState s = stateFor(nodeId);
        int count = s.failures.incrementAndGet();
        if (s.state == State.HALF_OPEN || count >= FAILURE_THRESHOLD) {
            if (s.state != State.OPEN) {
                s.openedAt.set(System.currentTimeMillis());
                s.state = State.OPEN;
                log.warn("Circuit OPEN for node {} after {} failure(s)", nodeId, count);
            }
        }
    }

    public State getState(String nodeId) {
        return stateFor(nodeId).state;
    }
}
