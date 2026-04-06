package com.distributedcache.core;

import com.fasterxml.jackson.annotation.JsonIgnore;

public class CacheEntry {

    private String value;
    private long createdAt;
    private long expiresAt;  // -1 means no expiry

    public CacheEntry() {}

    public CacheEntry(String value, long ttlSeconds) {
        this.value = value;
        this.createdAt = System.currentTimeMillis();
        this.expiresAt = ttlSeconds > 0
                ? this.createdAt + (ttlSeconds * 1000)
                : -1;
    }

    public CacheEntry(String value, long createdAt, long expiresAt) {
        this.value = value;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public String getValue() { return value; }
    public void setValue(String value) { this.value = value; }

    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) { this.createdAt = createdAt; }

    public long getExpiresAt() { return expiresAt; }
    public void setExpiresAt(long expiresAt) { this.expiresAt = expiresAt; }

    @JsonIgnore
    public boolean isExpired() {
        return expiresAt != -1 && System.currentTimeMillis() > expiresAt;
    }

    @JsonIgnore
    public long getRemainingTtlSeconds() {
        if (expiresAt == -1) return -1;
        long remaining = (expiresAt - System.currentTimeMillis()) / 1000;
        return Math.max(0, remaining);
    }
}
