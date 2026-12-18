package com.orderagent.agent.advisor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Spring AI CallAdvisor (order 300): binds traceId/threadId into SLF4J MDC (cleared in finally)
 * and records LLM call latency and token metrics.
 */
@Component
public class TraceAndMetricsAdvisor implements CallAdvisor {

    public static final int ORDER = 300;
    private static final Logger log = LoggerFactory.getLogger(TraceAndMetricsAdvisor.class);

    @Override
    public String getName() {
        return getClass().getSimpleName();
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        LlmCallContext ctx = extractContext(request);
        String prevTraceId = MDC.get("traceId");
        String prevThreadId = MDC.get("threadId");
        if (ctx != null) {
            if (ctx.traceId() != null && !ctx.traceId().isBlank()) {
                MDC.put("traceId", ctx.traceId());
            }
            if (ctx.threadId() != null && !ctx.threadId().isBlank()) {
                MDC.put("threadId", ctx.threadId());
            }
        }
        long startNanos = System.nanoTime();
        try {
            ChatClientResponse response = chain.nextCall(request);
            long latencyMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            int promptTokens = 0;
            int completionTokens = 0;
            if (response != null && response.chatResponse() != null) {
                ChatResponse chatResponse = response.chatResponse();
                Usage usage = chatResponse.getMetadata() == null ? null : chatResponse.getMetadata().getUsage();
                if (usage != null) {
                    promptTokens = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
                    completionTokens = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
                }
            }
            if (ctx != null) {
                ctx.recordLatencyMs(latencyMs);
            }
            log.debug("LLM call completed: latencyMs={}, promptTokens={}, completionTokens={}",
                    latencyMs, promptTokens, completionTokens);
            if (response == null) {
                return null;
            }
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("latencyMs", latencyMs);
            metrics.put("promptTokens", promptTokens);
            metrics.put("completionTokens", completionTokens);
            if (ctx != null && ctx.traceId() != null) {
                metrics.put("traceId", ctx.traceId());
            }
            if (ctx != null && ctx.threadId() != null) {
                metrics.put("threadId", ctx.threadId());
            }
            return response.mutate().context(metrics).build();
        } finally {
            restoreMdc("traceId", prevTraceId);
            restoreMdc("threadId", prevThreadId);
        }
    }

    private LlmCallContext extractContext(ChatClientRequest request) {
        if (request == null || request.context() == null) {
            return null;
        }
        Object value = request.context().get(LlmCallContext.CONTEXT_KEY);
        return value instanceof LlmCallContext ctx ? ctx : null;
    }

    private void restoreMdc(String key, String previous) {
        if (previous == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, previous);
        }
    }
}
