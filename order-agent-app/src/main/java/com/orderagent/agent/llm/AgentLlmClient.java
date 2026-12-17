package com.orderagent.agent.llm;

public interface AgentLlmClient {

    String mode();

    String model();

    Proposal analyze(String message, String orderSummary);

    record Usage(int promptTokens, int completionTokens) {
    }

    record Proposal(String intent, Long amountCents, String reason, String policyQuery, Usage usage, String mode) {
    }
}
