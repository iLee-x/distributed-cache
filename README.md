# Distributed Cache

A distributed in-memory cache built with Java and Spring Boot. It distributes data across a cluster of nodes using consistent hashing, replicates writes for durability, and provides a simple REST API for cache operations.

## Architecture Overview

```
                        ┌─────────────────────────────┐
                        │        nginx (port 80)       │
                        │       Round-robin LB         │
                        └──────┬──────────┬────────────┘
                               │          │
               ┌───────────────┘          └───────────────┐
               ▼                                           ▼
        ┌─────────────┐                          ┌─────────────┐
        │   Node 1    │◄────── replication ──────►   Node 2    │
        │  port 8080  │                          │  port 8081  │
        └──────┬──────┘                          └─────────────┘
               │                                       ▲
               │         replication                   │
               └───────────────────────────────────────┘
                                    │
                           ┌─────────────┐
                           │   Node 3    │
                           │  port 8082  │
                           └─────────────┘
```

Each node is identical — there is no designated master. Any node can serve any request. If the receiving node does not own the key, it proxies the request to the correct owner.

## Design Decisions

### Consistent Hashing

Keys are distributed across nodes using a consistent hash ring with virtual nodes (150 per physical node by default). Virtual nodes ensure uniform distribution and minimize key remapping when a node joins or leaves.

When a key arrives at any node, that node computes the hash to find the owner and either handles it locally or proxies to the owner. This means clients can connect to any node without needing to know the topology.

### Write-Through Replication

All writes go to the owner node first, which then asynchronously replicates to replica nodes via `/internal/replicate`. This gives:

- **Low write latency** — the client gets a response as soon as the owner writes, without waiting for replicas.
- **Fault tolerance** — data survives single-node failures as long as replication factor ≥ 1.

The trade-off is **eventual consistency**: there is a short window where replicas may be stale. This is acceptable for a cache workload where reads can tolerate slightly stale data.

### Read Replica Load Balancing

Read requests are load-balanced across the owner and all healthy replicas. A random candidate is selected from the set of healthy nodes that hold a copy of the key. This distributes read traffic evenly and improves throughput without additional infrastructure.

### Node Failure Detection

A background health checker pings all peer nodes via `/actuator/health` every 10 seconds. When a node fails:

1. It is removed from the consistent hash ring — no new keys are routed to it.
2. Existing requests fail fast instead of timing out.

When the node recovers, it is automatically re-added to the ring. No manual intervention is required.

### Circuit Breaker

All proxy and replication calls to peer nodes go through a per-node circuit breaker with three states:

| State | Behavior |
|---|---|
| **CLOSED** | Normal operation. Failures are counted. |
| **OPEN** | After 3 consecutive failures, calls are rejected immediately. Opens for 30 seconds. |
| **HALF_OPEN** | After the open period, one probe call is allowed. Success closes the circuit; failure re-opens it. |

This prevents a slow or unresponsive node from degrading the entire cluster by blocking threads on timeout.

### LRU Eviction with TTL

Each node maintains a local LRU (Least Recently Used) cache backed by a `LinkedHashMap` in access-order mode. When capacity is reached, the least recently accessed entry is evicted.

Each entry also carries an optional TTL. Expired entries are rejected on read and cleaned up by a background task every 30 seconds.

### Persistence

Each node periodically snapshots its local cache to disk as a JSON file (every 60 seconds by default). On startup, the snapshot is loaded back into memory. Only non-expired entries are persisted.

This is an RDB-style snapshot — not a write-ahead log — so entries written after the last snapshot may be lost on a hard crash.

## Request Flow

**Write (PUT)**
```
Client → nginx → Node A
  Node A: is owner?
    YES → write locally → async replicate to B, C → respond 200
    NO  → proxy PUT to owner Node B → respond 200
```

**Read (GET)**
```
Client → nginx → Node A
  Node A: pick a random healthy node from {owner + replicas}
    Self → read local cache → respond 200
    Other → proxy GET to that node → respond 200
```

## API Reference

### Cache Operations

| Method | Path | Description |
|---|---|---|
| `GET` | `/cache/{key}` | Retrieve a value |
| `PUT` | `/cache/{key}` | Store a value |
| `DELETE` | `/cache/{key}` | Remove a value |

**PUT request body:**
```json
{
  "value": "some-value",
  "ttlSeconds": 3600
}
```

**GET response:**
```json
{
  "key": "my-key",
  "value": "some-value",
  "ttlRemainingSeconds": 3541,
  "servedBy": "node-1"
}
```

### Admin Operations

| Method | Path | Description |
|---|---|---|
| `GET` | `/admin/stats` | Cache size, capacity, and TTL settings |
| `GET` | `/admin/cluster` | Cluster topology with health and circuit breaker state per node |
| `GET` | `/admin/key-info/{key}` | Owner and replica nodes for a specific key |
| `POST` | `/admin/flush` | Clear the local cache on this node |
| `POST` | `/admin/snapshot` | Trigger an immediate persistence snapshot |

## Running Locally

**Start the 3-node cluster:**
```bash
docker-compose up --build
```

This starts:
- `node-1` on port `8080`
- `node-2` on port `8081`
- `node-3` on port `8082`
- nginx load balancer on port `80`

**Example requests:**
```bash
# Write a value (through load balancer)
curl -X PUT http://localhost/cache/hello \
  -H "Content-Type: application/json" \
  -d '{"value": "world", "ttlSeconds": 60}'

# Read it back
curl http://localhost/cache/hello

# Check cluster health
curl http://localhost/admin/cluster
```

## Configuration

Key settings in `application.yml`, all overridable via environment variables:

| Variable | Default | Description |
|---|---|---|
| `CACHE_MAX_SIZE` | `10000` | Maximum number of entries per node |
| `CACHE_DEFAULT_TTL` | `3600` | Default TTL in seconds |
| `REPLICATION_FACTOR` | `1` | Number of replica copies per key |
| `CLUSTER_NODES` | `node-1:localhost:8080,...` | Comma-separated list of all nodes |
| `HEALTH_CHECK_INTERVAL_MS` | `10000` | How often to ping peer nodes |
| `RATE_LIMIT_RPS` | `100` | Requests per second per client IP |
| `RATE_LIMIT_BURST` | `200` | Burst capacity for rate limiter |
| `CACHE_PERSIST_PATH` | `/data/cache-snapshot.json` | Path for persistence snapshot |
