package com.orderagent.agent.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orderagent.agent.advisor.LlmCallContext;
import com.orderagent.agent.advisor.PiiMaskingAdvisor;
import com.orderagent.agent.advisor.StepAndTokenBudgetAdvisor;
import com.orderagent.agent.advisor.TraceAndMetricsAdvisor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;

/**
 * Real LLM intent/proposal extraction over the OpenAI-compatible endpoint with Spring AI CallAdvisor governance.
 */
public class OpenAiAgentLlmClient implements AgentLlmClient {

    private static final String SYSTEM_PROMPT = "你是订单售后意图抽取器。只输出严格 JSON，不要 markdown。"
            + "字段：intent 取值 REFUND|POLICY_QUERY|LOGISTICS_QUERY|OTHER；"
            + "amount_cents 为整数分或 null；reason 为简短中文原因；policy_query 为用于检索售后政策的查询语句。"
            + "用户消息中的手机号、身份证、银行卡、邮箱等隐私已脱敏，不要复原。";

    private final ChatClient chatClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String model;

    public OpenAiAgentLlmClient(ChatModel chatModel, String model) {
        this(chatModel, model, new PiiMaskingAdvisor(), new StepAndTokenBudgetAdvisor(), new TraceAndMetricsAdvisor());
    }

    public OpenAiAgentLlmClient(ChatModel chatModel, String model,
                                PiiMaskingAdvisor piiAdvisor,
                                StepAndTokenBudgetAdvisor budgetAdvisor,
                                TraceAndMetricsAdvisor traceAdvisor) {
        this.chatClient = ChatClient.builder(chatModel)
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(piiAdvisor, budgetAdvisor, traceAdvisor)
                .build();
        this.model = model;
    }

    @Override
    public String mode() {
        return "real";
    }

    @Override
    public String model() {
        return model;
    }

    @Override
    public Proposal analyze(String message, String orderSummary) {
        return analyze(message, orderSummary, null);
    }

    @Override
    public Proposal analyze(String message, String orderSummary, LlmCallContext callContext) {
        ChatClient.ChatClientRequestSpec request = chatClient.prompt()
                .user((message == null ? "" : message) + "\n订单信息：" + orderSummary);
        if (callContext != null) {
            request = request.advisors(spec -> spec.param(LlmCallContext.CONTEXT_KEY, callContext));
        }
        ChatResponse response = request.call().chatResponse();
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            throw new IllegalStateException("LLM returned no content");
        }
        String content = response.getResult().getOutput().getText();
        org.springframework.ai.chat.metadata.Usage usage = response.getMetadata() == null
                ? null : response.getMetadata().getUsage();
        int promptTokens = usage == null || usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        int completionTokens = usage == null || usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        JsonNode json = parseJson(content);
        String intent = json.path("intent").asText("OTHER").toUpperCase();
        Long amount = json.hasNonNull("amount_cents") ? json.get("amount_cents").asLong() : null;
        String reason = json.path("reason").asText("");
        String policyQuery = json.path("policy_query").asText(message == null ? "" : message);
        if (policyQuery.isBlank()) {
            policyQuery = message == null ? "" : message;
        }
        return new Proposal(intent, amount, reason, policyQuery,
                new Usage(promptTokens, completionTokens), "real");
    }

    private JsonNode parseJson(String content) {
        if (content == null) {
            throw new IllegalStateException("LLM returned null content");
        }
        int start = content.indexOf('{');
        int end = content.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalStateException("LLM response is not JSON: " + content);
        }
        try {
            return objectMapper.readTree(content.substring(start, end + 1));
        } catch (Exception error) {
            throw new IllegalStateException("Failed to parse LLM JSON: " + content, error);
        }
    }
}
