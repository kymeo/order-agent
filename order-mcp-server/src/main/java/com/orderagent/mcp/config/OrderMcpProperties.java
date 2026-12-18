package com.orderagent.mcp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

@Component
@ConfigurationProperties(prefix = "order-mcp")
public class OrderMcpProperties {

    private LocalDate businessDate = LocalDate.of(2026, 12, 16);
    private Lock lock = new Lock();
    private Callback callback = new Callback();
    private Cors cors = new Cors();

    public LocalDate getBusinessDate() {
        return businessDate;
    }

    public void setBusinessDate(LocalDate businessDate) {
        this.businessDate = businessDate;
    }

    public Lock getLock() {
        return lock;
    }

    public void setLock(Lock lock) {
        this.lock = lock;
    }

    public Callback getCallback() {
        return callback;
    }

    public void setCallback(Callback callback) {
        this.callback = callback;
    }

    public Cors getCors() {
        return cors;
    }

    public void setCors(Cors cors) {
        this.cors = cors;
    }

    public static class Lock {
        private long waitMs = 3000L;
        private long leaseMs = -1L;

        public long getWaitMs() {
            return waitMs;
        }

        public void setWaitMs(long waitMs) {
            this.waitMs = waitMs;
        }

        public long getLeaseMs() {
            return leaseMs;
        }

        public void setLeaseMs(long leaseMs) {
            this.leaseMs = leaseMs;
        }
    }

    public static class Callback {
        private String streamKey = "stream:refund:callback";
        private String group = "refund-callback-group";
        private int maxAttempts = 5;
        private long baseBackoffMs = 200L;
        private long claimMinIdleMs = 30000L;

        public String getStreamKey() {
            return streamKey;
        }

        public void setStreamKey(String streamKey) {
            this.streamKey = streamKey;
        }

        public String getGroup() {
            return group;
        }

        public void setGroup(String group) {
            this.group = group;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public long getBaseBackoffMs() {
            return baseBackoffMs;
        }

        public void setBaseBackoffMs(long baseBackoffMs) {
            this.baseBackoffMs = baseBackoffMs;
        }

        public long getClaimMinIdleMs() {
            return claimMinIdleMs;
        }

        public void setClaimMinIdleMs(long claimMinIdleMs) {
            this.claimMinIdleMs = claimMinIdleMs;
        }
    }

    public static class Cors {
        private String allowedOrigins = "http://localhost:8080";

        public String getAllowedOrigins() {
            return allowedOrigins;
        }

        public void setAllowedOrigins(String allowedOrigins) {
            this.allowedOrigins = allowedOrigins;
        }
    }
}
