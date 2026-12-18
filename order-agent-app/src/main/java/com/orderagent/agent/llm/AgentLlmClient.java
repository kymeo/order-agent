package com.orderagent.agent.llm;

import com.orderagent.agent.advisor.LlmCallContext;

public interface AgentLlmClient {

    String mode();

    String model();

    Proposal analyze(String message, String orderSummary);

    default Proposal analyze(String message, String orderSummary, LlmCallContext callContext) {
        return analyze(message, orderSummary);
    }

    record Usage(int promptTokens, int completionTokens) {
    }

    record Proposal(String intent, Long amountCents, String reason, String policyQuery, Usage usage, String mode) {
    }
}
