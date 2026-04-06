package com.distributedcache.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Background maintenance:
 *   - Periodic TTL cleanup (scan and remove expired entries)
 *   - Async thread pool for replication workers
 */
@Configuration
@EnableAsync
public class CacheMaintenanceService {

    private static final Logger log = LoggerFactory.getLogger(CacheMaintenanceService.class);

    private final LRUCache lruCache;

    public CacheMaintenanceService(LRUCache lruCache) {
        this.lruCache = lruCache;
    }

    @Scheduled(fixedDelayString = "${cache.cleanup-interval-seconds:30}000")
    public void cleanupExpired() {
        int removed = lruCache.cleanup();
        if (removed > 0) {
            log.debug("TTL cleanup: removed {} expired entries, size now: {}", removed, lruCache.size());
        }
    }

    @Bean("replicationExecutor")
    public ThreadPoolTaskExecutor replicationExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(500);
        executor.setThreadNamePrefix("replication-worker-");
        // Wait up to 30s for in-flight replication tasks to finish on shutdown
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}
