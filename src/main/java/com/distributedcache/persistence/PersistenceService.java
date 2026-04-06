package com.distributedcache.persistence;

import com.distributedcache.config.CacheProperties;
import com.distributedcache.core.CacheEntry;
import com.distributedcache.core.LRUCache;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.util.Map;

/**
 * RDB-style periodic snapshot persistence.
 * On startup: loads the last snapshot from disk.
 * Periodically: writes a snapshot atomically (write-to-tmp then rename).
 */
@Service
public class PersistenceService {

    private static final Logger log = LoggerFactory.getLogger(PersistenceService.class);

    private final LRUCache lruCache;
    private final CacheProperties cacheProperties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PersistenceService(LRUCache lruCache, CacheProperties cacheProperties) {
        this.lruCache = lruCache;
        this.cacheProperties = cacheProperties;
    }

    @PostConstruct
    public void loadFromDisk() {
        if (!cacheProperties.getPersistence().isEnabled()) return;
        File file = new File(cacheProperties.getPersistence().getFilePath());
        if (!file.exists()) {
            log.info("No snapshot found at {}, starting fresh", file.getAbsolutePath());
            return;
        }
        try {
            Map<String, CacheEntry> snapshot = objectMapper.readValue(
                    file, new TypeReference<Map<String, CacheEntry>>() {});
            lruCache.loadSnapshot(snapshot);
            log.info("Restored {} entries from {}", snapshot.size(), file.getAbsolutePath());
        } catch (IOException e) {
            log.error("Failed to load snapshot: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${cache.persistence.interval-seconds:60}000")
    public void saveToDisk() {
        if (!cacheProperties.getPersistence().isEnabled()) return;
        Map<String, CacheEntry> snapshot = lruCache.snapshot();
        File file = new File(cacheProperties.getPersistence().getFilePath());
        try {
            file.getParentFile().mkdirs();
            File tmp = new File(file.getAbsolutePath() + ".tmp");
            objectMapper.writeValue(tmp, snapshot);
            if (!tmp.renameTo(file)) {
                // Fallback for cross-device rename
                objectMapper.writeValue(file, snapshot);
                tmp.delete();
            }
            log.debug("Persisted {} entries to {}", snapshot.size(), file.getAbsolutePath());
        } catch (IOException e) {
            log.error("Failed to persist snapshot: {}", e.getMessage());
        }
    }
}
