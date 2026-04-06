package com.distributedcache.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "rate-limit")
public class RateLimitProperties {

    private boolean enabled = true;
    private long requestsPerSecond = 100;
    private long burstCapacity = 200;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public long getRequestsPerSecond() { return requestsPerSecond; }
    public void setRequestsPerSecond(long requestsPerSecond) { this.requestsPerSecond = requestsPerSecond; }

    public long getBurstCapacity() { return burstCapacity; }
    public void setBurstCapacity(long burstCapacity) { this.burstCapacity = burstCapacity; }
}
