package com.orderagent.mcp.callback;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "order-mcp.callback", name = "scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class RefundCallbackScheduler {

    private static final Logger log = LoggerFactory.getLogger(RefundCallbackScheduler.class);

    private final RefundCallbackConsumer consumer;

    public RefundCallbackScheduler(RefundCallbackConsumer consumer) {
        this.consumer = consumer;
    }

    @Scheduled(fixedDelayString = "${order-mcp.callback.poll-delay-ms:500}")
    public void poll() {
        try {
            consumer.pollOnce();
        } catch (RuntimeException e) {
            log.warn("Refund callback poll failed: {}", e.getMessage());
        }
    }
}
