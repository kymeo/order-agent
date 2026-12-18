package com.orderagent.agent.advisor;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-thread mutable governance context shared across Spring AI CallAdvisor invocations.
 */
public final class LlmCallContext {

    public static final String CONTEXT_KEY = "orderAgent.llmCallContext";

    private final String threadId;
    private final String traceId;
    private final int maxSteps;
    private final int maxTokensPerThread;
    private final AtomicInteger llmSteps = new AtomicInteger(0);
    private final AtomicInteger promptTokens = new AtomicInteger(0);
    private final AtomicInteger completionTokens = new AtomicInteger(0);
    private final AtomicInteger callCount = new AtomicInteger(0);
    private final AtomicLong totalLatencyMs = new AtomicLong(0);
    private final AtomicLong lastLatencyMs = new AtomicLong(-1);

    public LlmCallContext(String threadId, String traceId, int maxSteps, int maxTokensPerThread) {
        this.threadId = threadId;
        this.traceId = traceId;
        this.maxSteps = maxSteps <= 0 ? 8 : maxSteps;
        this.maxTokensPerThread = maxTokensPerThread <= 0 ? 20000 : maxTokensPerThread;
    }

    public String threadId() {
        return threadId;
    }

    public String traceId() {
        return traceId;
    }

    public int maxSteps() {
        return maxSteps;
    }

    public int maxTokensPerThread() {
        return maxTokensPerThread;
    }

    public int incrementLlmSteps() {
        return llmSteps.incrementAndGet();
    }

    public int llmSteps() {
        return llmSteps.get();
    }

    public void recordUsage(int prompt, int completion) {
        if (prompt > 0) {
            promptTokens.addAndGet(prompt);
        }
        if (completion > 0) {
            completionTokens.addAndGet(completion);
        }
    }

    public int promptTokens() {
        return promptTokens.get();
    }

    public int completionTokens() {
        return completionTokens.get();
    }

    public int totalTokens() {
        return promptTokens.get() + completionTokens.get();
    }

    public void recordLatencyMs(long latencyMs) {
        long clamped = Math.max(0L, latencyMs);
        lastLatencyMs.set(clamped);
        totalLatencyMs.addAndGet(clamped);
        callCount.incrementAndGet();
    }

    public long totalLatencyMs() {
        return totalLatencyMs.get();
    }

    public long lastLatencyMs() {
        return lastLatencyMs.get();
    }

    public int callCount() {
        return callCount.get();
    }
}
