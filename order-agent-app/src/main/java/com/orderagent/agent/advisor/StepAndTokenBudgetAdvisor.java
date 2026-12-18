package com.orderagent.agent.advisor;

import com.orderagent.agent.config.AgentProperties;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Spring AI CallAdvisor (order 200): enforces per-thread LLM step and token budgets before calling
 * the model, and accumulates prompt/completion usage after each call.
 */
@Component
public class StepAndTokenBudgetAdvisor implements CallAdvisor {

    public static final int ORDER = 200;

    private final int defaultMaxSteps;
    private final int defaultMaxTokensPerThread;

    public StepAndTokenBudgetAdvisor() {
        this(8, 20000);
    }

    @Autowired
    public StepAndTokenBudgetAdvisor(AgentProperties properties) {
        this(properties.getLlm().getMaxSteps(), properties.getLlm().getMaxTokensPerThread());
    }

    public StepAndTokenBudgetAdvisor(int defaultMaxSteps, int defaultMaxTokensPerThread) {
        this.defaultMaxSteps = defaultMaxSteps <= 0 ? 8 : defaultMaxSteps;
        this.defaultMaxTokensPerThread = defaultMaxTokensPerThread <= 0 ? 20000 : defaultMaxTokensPerThread;
    }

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
        if (ctx != null) {
            int maxTokens = ctx.maxTokensPerThread() > 0 ? ctx.maxTokensPerThread() : defaultMaxTokensPerThread;
            int usedTokens = ctx.totalTokens();
            if (usedTokens >= maxTokens) {
                throw new AgentBudgetExceededException("TOKENS", usedTokens, maxTokens,
                        "Thread token budget exceeded (" + usedTokens + "/" + maxTokens
                                + ") for thread " + ctx.threadId());
            }
            int maxSteps = ctx.maxSteps() > 0 ? ctx.maxSteps() : defaultMaxSteps;
            int step = ctx.incrementLlmSteps();
            if (step > maxSteps) {
                throw new AgentBudgetExceededException("STEPS", step, maxSteps,
                        "Thread step budget exceeded (" + step + "/" + maxSteps
                                + ") for thread " + ctx.threadId());
            }
        }

        ChatClientResponse response = chain.nextCall(request);

        if (ctx != null && response != null && response.chatResponse() != null) {
            ChatResponse chatResponse = response.chatResponse();
            Usage usage = chatResponse.getMetadata() == null ? null : chatResponse.getMetadata().getUsage();
            if (usage != null) {
                int promptTokens = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
                int completionTokens = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
                ctx.recordUsage(promptTokens, completionTokens);
            }
        }
        return response;
    }

    private LlmCallContext extractContext(ChatClientRequest request) {
        if (request == null || request.context() == null) {
            return null;
        }
        Object value = request.context().get(LlmCallContext.CONTEXT_KEY);
        return value instanceof LlmCallContext ctx ? ctx : null;
    }
}
