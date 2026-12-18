package com.orderagent.agent.llm;

import com.orderagent.agent.advisor.LlmCallContext;

import java.util.Map;

public interface AgentLlmClient {

    String mode();

    String model();

    Proposal analyze(String message, String orderSummary);

    default Proposal analyze(String message, String orderSummary, LlmCallContext callContext) {
        return analyze(message, orderSummary);
    }

    default ReactAction reactStep(String message, String scratchpad, LlmCallContext callContext) {
        return new ReactAction("Fallback finish", "finish", Map.of(),
                "无法继续推理，请稍后重试。", new Usage(0, 0), mode());
    }

    record Usage(int promptTokens, int completionTokens) {
    }

    record Proposal(String intent, Long amountCents, String reason, String policyQuery,
                    String newAddress, Usage usage, String mode) {
        public Proposal(String intent, Long amountCents, String reason, String policyQuery,
                        Usage usage, String mode) {
            this(intent, amountCents, reason, policyQuery, null, usage, mode);
        }
    }

    record ReactAction(String thought, String action, Map<String, Object> args,
                       String finalAnswer, Usage usage, String mode) {
        public ReactAction {
            args = args == null ? Map.of() : args;
        }
    }
}
