package com.orderagent.common.dto;

import java.time.Instant;
import java.util.Map;

/**
 * Unified SSE payload emitted by order-agent-app for the 3-column UI and black-box evals.
 */
public record AgentStreamEvent(
        String type,
        String threadId,
        String traceId,
        String node,
        String content,
        Map<String, Object> metadata,
        Instant timestamp
) {
    public static AgentStreamEvent of(String type, String threadId, String traceId, String node, String content, Map<String, Object> metadata) {
        return new AgentStreamEvent(type, threadId, traceId, node, content, metadata == null ? Map.of() : metadata, Instant.now());
    }
}
