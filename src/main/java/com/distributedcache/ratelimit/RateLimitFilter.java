package com.distributedcache.ratelimit;

import com.distributedcache.config.RateLimitProperties;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.Refill;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-IP rate limiter using the token bucket algorithm (Bucket4j).
 * Each client IP gets its own bucket with `requestsPerSecond` tokens/sec
 * and a burst capacity of `burstCapacity`.
 *
 * Traffic to /internal/** and /actuator/** is exempt (node-to-node).
 *
 * Stale buckets (IPs inactive for 10 minutes) are evicted every 5 minutes
 * to prevent unbounded memory growth.
 */
@Component
public class RateLimitFilter implements Filter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);
    private static final long BUCKET_TTL_MS = Duration.ofMinutes(10).toMillis();

    private final RateLimitProperties props;

    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();
    /** Tracks the last access timestamp (ms) for each IP bucket. */
    private final ConcurrentHashMap<String, Long> lastAccess = new ConcurrentHashMap<>();

    public RateLimitFilter(RateLimitProperties props) {
        this.props = props;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {

        HttpServletRequest httpReq = (HttpServletRequest) request;
        HttpServletResponse httpResp = (HttpServletResponse) response;

        String path = httpReq.getRequestURI();
        if (!props.isEnabled() || path.startsWith("/internal") || path.startsWith("/actuator")) {
            chain.doFilter(request, response);
            return;
        }

        String clientIp = getClientIp(httpReq);
        Bucket bucket = buckets.computeIfAbsent(clientIp, this::newBucket);
        lastAccess.put(clientIp, System.currentTimeMillis());

        if (bucket.tryConsume(1)) {
            chain.doFilter(request, response);
        } else {
            log.warn("Rate limit exceeded for IP: {}", clientIp);
            httpResp.setStatus(429);
            httpResp.setContentType("application/json");
            httpResp.getWriter().write("{\"error\":\"Too Many Requests\",\"retryAfterSeconds\":1}");
        }
    }

    /** Evicts buckets for IPs that haven't made a request in the last 10 minutes. */
    @Scheduled(fixedDelay = 300_000) // every 5 minutes
    public void evictStaleBuckets() {
        long cutoff = System.currentTimeMillis() - BUCKET_TTL_MS;
        int[] removed = {0};
        lastAccess.entrySet().removeIf(e -> {
            if (e.getValue() < cutoff) {
                buckets.remove(e.getKey());
                removed[0]++;
                return true;
            }
            return false;
        });
        if (removed[0] > 0) {
            log.debug("Evicted {} stale rate-limit buckets; active IPs: {}", removed[0], buckets.size());
        }
    }

    private Bucket newBucket(String ip) {
        return Bucket.builder()
                .addLimit(Bandwidth.classic(
                        props.getBurstCapacity(),
                        Refill.greedy(props.getRequestsPerSecond(), Duration.ofSeconds(1))))
                .build();
    }

    private String getClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        return (forwarded != null && !forwarded.isBlank())
                ? forwarded.split(",")[0].trim()
                : request.getRemoteAddr();
    }

    @Bean
    public FilterRegistrationBean<RateLimitFilter> rateLimitFilterRegistration(RateLimitFilter filter) {
        FilterRegistrationBean<RateLimitFilter> bean = new FilterRegistrationBean<>(filter);
        bean.addUrlPatterns("/cache/*", "/admin/*");
        bean.setOrder(1);
        return bean;
    }
}
