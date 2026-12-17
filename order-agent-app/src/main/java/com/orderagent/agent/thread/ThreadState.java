package com.orderagent.agent.thread;

import java.time.Instant;
import java.util.Map;

public record ThreadState(
        String threadId,
        String ticketId,
        String userId,
        String orderId,
        String shopId,
        String status,
        String approvalId,
        Map<String, Object> data,
        Instant createdAt,
        Instant updatedAt) {

    public ThreadState {
        data = data == null ? Map.of() : data;
    }
}
