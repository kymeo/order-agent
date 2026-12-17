package com.orderagent.agent.llm;

import com.orderagent.agent.config.AgentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * llmMode router: offline-rule (forced), real (forced), or auto (real model with deterministic fallback on error).
 */
@Component
public class AgentLlmRouter implements AgentLlmClient {

    private static final Logger log = LoggerFactory.getLogger(AgentLlmRouter.class);

    private final OfflineRuleLlmClient offline = new OfflineRuleLlmClient();
    private final OpenAiAgentLlmClient real;
    private final boolean allowFallback;
    private final String model;
    private volatile AgentLlmClient active;

    public AgentLlmRouter(AgentProperties properties, ObjectProvider<ChatModel> chatModels) {
        this.model = properties.getLlm().getModel();
        String configured = properties.getLlm().getMode() == null ? "auto"
                : properties.getLlm().getMode().trim().toLowerCase(Locale.ROOT);
        boolean offlineOnly = "offline-rule".equals(configured) || "offline".equals(configured);
        ChatModel chatModel = offlineOnly ? null : chatModels.getIfAvailable();
        if (offlineOnly || chatModel == null) {
            this.real = null;
            this.allowFallback = false;
            this.active = offline;
        } else {
            this.real = new OpenAiAgentLlmClient(chatModel, model);
            this.allowFallback = !"real".equals(configured);
            this.active = real;
        }
    }

    @Override
    public String mode() {
        return active.mode();
    }

    @Override
    public String model() {
        return active == offline ? offline.model() : model;
    }

    @Override
    public Proposal analyze(String message, String orderSummary) {
        AgentLlmClient delegate = active;
        if (delegate == offline) {
            return offline.analyze(message, orderSummary);
        }
        try {
            return delegate.analyze(message, orderSummary);
        } catch (RuntimeException error) {
            if (!allowFallback) {
                throw error;
            }
            log.warn("Real LLM call failed ({}); switching to offline-rule", error.getMessage());
            synchronized (this) {
                if (active == delegate) {
                    active = offline;
                }
            }
            return offline.analyze(message, orderSummary);
        }
    }
}
