package com.orderagent.agent.orchestrator;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class AgentRunRegistry {

    private final Map<String, AgentRunContext> activeRuns = new ConcurrentHashMap<>();

    public void register(String threadId, AgentRunContext context) {
        activeRuns.put(threadId, context);
    }

    public void unregister(String threadId, AgentRunContext context) {
        activeRuns.remove(threadId, context);
    }

    public boolean cancel(String threadId) {
        AgentRunContext context = activeRuns.get(threadId);
        if (context == null) {
            return false;
        }
        context.cancel();
        return true;
    }

    public Optional<AgentRunContext> find(String threadId) {
        return Optional.ofNullable(activeRuns.get(threadId));
    }
}
