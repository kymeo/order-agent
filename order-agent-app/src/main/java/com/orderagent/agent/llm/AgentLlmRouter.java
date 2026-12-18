package com.orderagent.agent.llm;

import com.orderagent.agent.advisor.AgentBudgetExceededException;
import com.orderagent.agent.advisor.LlmCallContext;
import com.orderagent.agent.advisor.PiiMaskingAdvisor;
import com.orderagent.agent.advisor.StepAndTokenBudgetAdvisor;
import com.orderagent.agent.advisor.TraceAndMetricsAdvisor;
import com.orderagent.agent.config.AgentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * llmMode router: offline-rule (forced), real (forced), or auto (real model with per-call fallback on error).
 */
@Component
public class AgentLlmRouter implements AgentLlmClient {

    private static final Logger log = LoggerFactory.getLogger(AgentLlmRouter.class);

    private final AgentLlmClient offline;
    private final AgentLlmClient real;
    private final boolean allowFallback;
    private final String model;
    private volatile String activeMode;

    public AgentLlmRouter(AgentProperties properties, ObjectProvider<ChatModel> chatModels) {
        this(properties, chatModels, new PiiMaskingAdvisor(), new StepAndTokenBudgetAdvisor(properties),
                new TraceAndMetricsAdvisor());
    }

    @Autowired
    public AgentLlmRouter(AgentProperties properties, ObjectProvider<ChatModel> chatModels,
                          PiiMaskingAdvisor piiAdvisor, StepAndTokenBudgetAdvisor budgetAdvisor,
                          TraceAndMetricsAdvisor traceAdvisor) {
        this(properties, resolveReal(properties, chatModels, piiAdvisor, budgetAdvisor, traceAdvisor),
                new OfflineRuleLlmClient());
    }

    AgentLlmRouter(AgentProperties properties, AgentLlmClient real, AgentLlmClient offline) {
        this.offline = offline;
        this.model = properties.getLlm().getModel();
        String configured = normalizeMode(properties.getLlm().getMode());
        if (isOfflineOnly(configured) || real == null) {
            this.real = null;
            this.allowFallback = false;
            this.activeMode = offline.mode();
        } else {
            this.real = real;
            this.allowFallback = !"real".equals(configured);
            this.activeMode = real.mode();
        }
    }

    private static AgentLlmClient resolveReal(AgentProperties properties, ObjectProvider<ChatModel> chatModels,
                                              PiiMaskingAdvisor piiAdvisor,
                                              StepAndTokenBudgetAdvisor budgetAdvisor,
                                              TraceAndMetricsAdvisor traceAdvisor) {
        if (isOfflineOnly(normalizeMode(properties.getLlm().getMode()))) {
            return null;
        }
        ChatModel chatModel = chatModels.getIfAvailable();
        return chatModel == null ? null : new OpenAiAgentLlmClient(chatModel, properties.getLlm().getModel(),
                piiAdvisor, budgetAdvisor, traceAdvisor);
    }

    private static String normalizeMode(String mode) {
        return mode == null ? "auto" : mode.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isOfflineOnly(String configured) {
        return "offline-rule".equals(configured) || "offline".equals(configured);
    }

    @Override
    public String mode() {
        return activeMode;
    }

    @Override
    public String model() {
        return offline.mode().equals(activeMode) ? offline.model() : model;
    }

    @Override
    public Proposal analyze(String message, String orderSummary) {
        return analyze(message, orderSummary, null);
    }

    @Override
    public Proposal analyze(String message, String orderSummary, LlmCallContext callContext) {
        if (real == null) {
            activeMode = offline.mode();
            return invokeAnalyze(offline, message, orderSummary, callContext);
        }
        try {
            Proposal proposal = invokeAnalyze(real, message, orderSummary, callContext);
            activeMode = proposal.mode() == null || proposal.mode().isBlank() ? real.mode() : proposal.mode();
            return proposal;
        } catch (AgentBudgetExceededException budgetError) {
            throw budgetError;
        } catch (RuntimeException error) {
            if (!allowFallback) {
                throw error;
            }
            log.warn("Real LLM call failed ({}); falling back to offline-rule for this call", error.getMessage());
            activeMode = offline.mode();
            return invokeAnalyze(offline, message, orderSummary, callContext);
        }
    }

    private Proposal invokeAnalyze(AgentLlmClient client, String message, String orderSummary,
                                   LlmCallContext callContext) {
        return callContext == null
                ? client.analyze(message, orderSummary)
                : client.analyze(message, orderSummary, callContext);
    }

    @Override
    public ReactAction reactStep(String message, String scratchpad, LlmCallContext callContext) {
        if (real == null) {
            activeMode = offline.mode();
            return offline.reactStep(message, scratchpad, callContext);
        }
        try {
            ReactAction step = real.reactStep(message, scratchpad, callContext);
            activeMode = step.mode() == null || step.mode().isBlank() ? real.mode() : step.mode();
            return step;
        } catch (AgentBudgetExceededException budgetError) {
            throw budgetError;
        } catch (RuntimeException error) {
            if (!allowFallback) {
                throw error;
            }
            log.warn("Real LLM reactStep failed ({}); falling back to offline-rule for this call", error.getMessage());
            activeMode = offline.mode();
            return offline.reactStep(message, scratchpad, callContext);
        }
    }
}
