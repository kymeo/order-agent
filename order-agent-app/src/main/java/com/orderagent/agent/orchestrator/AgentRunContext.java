package com.orderagent.agent.orchestrator;

import com.orderagent.agent.advisor.AgentBudgetExceededException;
import com.orderagent.agent.advisor.LlmCallContext;
import com.orderagent.agent.llm.AgentLlmClient;
import com.orderagent.agent.thread.ThreadEventRepository;
import com.orderagent.common.dto.AgentStreamEvent;
import com.orderagent.common.security.PiiSanitizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Per-run mutable context: cancellation token, step budget, LLM usage/token metrics and event emission
 * (persisted to thread_events + streamed to the SSE sink, with PII masking applied).
 */
public class AgentRunContext {

    private static final Logger log = LoggerFactory.getLogger(AgentRunContext.class);

    private final String threadId;
    private final String ticketId;
    private final String userId;
    private final String orderId;
    private final String traceId;
    private final String message;
    private final String mode;
    private final String approvalId;
    private final Long approvalAmountCents;
    private final boolean resume;
    private final Consumer<AgentStreamEvent> sink;
    private final ThreadEventRepository eventRepository;
    private final int maxSteps;
    private final LlmCallContext llmCallContext;
    private final long startNanos = System.nanoTime();
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicInteger steps = new AtomicInteger(0);
    private volatile long firstTokenMs = -1;
    private volatile int promptTokens = 0;
    private volatile int completionTokens = 0;
    private volatile String llmMode = "offline-rule";

    public AgentRunContext(String threadId, String ticketId, String userId, String orderId, String traceId,
                           String message, String mode, String approvalId, Long approvalAmountCents, boolean resume,
                           Consumer<AgentStreamEvent> sink, ThreadEventRepository eventRepository, int maxSteps) {
        this(threadId, ticketId, userId, orderId, traceId, message, mode, approvalId, approvalAmountCents, resume,
                sink, eventRepository, maxSteps, 20000);
    }

    public AgentRunContext(String threadId, String ticketId, String userId, String orderId, String traceId,
                           String message, String mode, String approvalId, Long approvalAmountCents, boolean resume,
                           Consumer<AgentStreamEvent> sink, ThreadEventRepository eventRepository,
                           int maxSteps, int maxTokensPerThread) {
        this.threadId = threadId;
        this.ticketId = ticketId;
        this.userId = userId;
        this.orderId = orderId;
        this.traceId = traceId;
        this.message = message;
        this.mode = mode;
        this.approvalId = approvalId;
        this.approvalAmountCents = approvalAmountCents;
        this.resume = resume;
        this.sink = sink;
        this.eventRepository = eventRepository;
        this.maxSteps = maxSteps <= 0 ? 8 : maxSteps;
        this.llmCallContext = new LlmCallContext(threadId, traceId, this.maxSteps, maxTokensPerThread);
    }

    public LlmCallContext llmCallContext() {
        return llmCallContext;
    }

    public String threadId() {
        return threadId;
    }

    public String ticketId() {
        return ticketId;
    }

    public String userId() {
        return userId;
    }

    public String orderId() {
        return orderId;
    }

    public String traceId() {
        return traceId;
    }

    public String message() {
        return message;
    }

    public String mode() {
        return mode;
    }

    public String approvalId() {
        return approvalId;
    }

    public Long approvalAmountCents() {
        return approvalAmountCents;
    }

    public boolean resume() {
        return resume;
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    public void cancel() {
        cancelled.set(true);
    }

    public void enterStep(String node) {
        int count = steps.incrementAndGet();
        if (count > maxSteps) {
            throw new AgentBudgetExceededException("STEPS", count, maxSteps,
                    "Step limit exceeded (" + maxSteps + ") at node " + node);
        }
    }

    public int steps() {
        return steps.get();
    }

    public void recordLlm(AgentLlmClient.Usage usage, String modeUsed) {
        if (usage != null) {
            promptTokens += usage.promptTokens();
            completionTokens += usage.completionTokens();
        }
        if (modeUsed != null && !modeUsed.isBlank()) {
            llmMode = modeUsed;
        }
    }

    public void markFirstToken() {
        if (firstTokenMs < 0) {
            firstTokenMs = (System.nanoTime() - startNanos) / 1_000_000;
        }
    }

    public String llmMode() {
        return llmMode;
    }

    public Map<String, Object> metricsMap() {
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("promptTokens", promptTokens);
        metrics.put("completionTokens", completionTokens);
        metrics.put("ttftMs", firstTokenMs < 0 ? 0 : firstTokenMs);
        metrics.put("latencyMs", (System.nanoTime() - startNanos) / 1_000_000);
        metrics.put("mode", mode);
        metrics.put("llmMode", llmMode);
        metrics.put("steps", steps.get());
        return metrics;
    }

    public void emit(String type, String node, String content, Map<String, Object> metadata) {
        String safeContent = PiiSanitizer.mask(content);
        Map<String, Object> safeMetadata = sanitizeMetadata(metadata);
        AgentStreamEvent event = AgentStreamEvent.of(type, threadId, traceId, node, safeContent, safeMetadata);
        try {
            eventRepository.append(threadId, event);
        } catch (RuntimeException error) {
            log.warn("Failed to persist event {} for thread {}: {}", type, threadId, error.getMessage());
        }
        if (sink != null) {
            try {
                sink.accept(event);
            } catch (RuntimeException error) {
                log.warn("Failed to emit event {} to sink for thread {}: {}", type, threadId, error.getMessage());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> sanitizeMetadata(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> safe = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : metadata.entrySet()) {
            safe.put(entry.getKey(), sanitizeValue(entry.getValue()));
        }
        return safe;
    }

    @SuppressWarnings("unchecked")
    private Object sanitizeValue(Object value) {
        if (value instanceof String text) {
            return PiiSanitizer.mask(text);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> nested = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                nested.put(String.valueOf(entry.getKey()), sanitizeValue(entry.getValue()));
            }
            return nested;
        }
        if (value instanceof List<?> list) {
            List<Object> nested = new ArrayList<>(list.size());
            for (Object item : list) {
                nested.add(sanitizeValue(item));
            }
            return nested;
        }
        return value;
    }
}
