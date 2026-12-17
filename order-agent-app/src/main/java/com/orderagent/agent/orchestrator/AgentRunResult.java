package com.orderagent.agent.orchestrator;

import com.orderagent.common.dto.AgentStreamEvent;

import java.util.List;
import java.util.Map;

public record AgentRunResult(
        String threadId,
        String status,
        String finalAnswer,
        List<AgentStreamEvent> events,
        Map<String, Object> metrics) {
}
