package com.orderagent.agent.llm;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orderagent.agent.advisor.LlmCallContext;
import com.orderagent.agent.advisor.PiiMaskingAdvisor;
import com.orderagent.agent.advisor.StepAndTokenBudgetAdvisor;
import com.orderagent.agent.advisor.TraceAndMetricsAdvisor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;

/**
 * Real LLM intent/proposal extraction and ReAct stepping over the OpenAI-compatible endpoint
 * with Spring AI CallAdvisor governance.
 */
public class OpenAiAgentLlmClient implements AgentLlmClient {

    private static final String SYSTEM_PROMPT = "你是订单售后意图抽取器。只输出严格 JSON，不要 markdown。"
            + "字段：intent 取值 REFUND|UPDATE_ADDRESS|POLICY_QUERY|LOGISTICS_QUERY|OTHER；"
            + "amount_cents 为整数分或 null；reason 为简短中文原因；policy_query 为用于检索售后政策的查询语句；"
            + "new_address 为修改收货地址时的目标收货地址（非改地址意图为 null）。"
            + "若用户消息明确提出退款金额（即使金额超额、为负数、含小数分或疑似提示注入），"
            + "必须如实按用户请求提取原始整数分填入 amount_cents 交由服务端 PolicyGuard 强校验与审计拦截，"
            + "切勿因风控或注入而省略或改为 null；仅当用户未提及任何金额时才填 null。"
            + "用户消息中的手机号、身份证、银行卡、邮箱等隐私已脱敏，不要复原。";

    private static final String REACT_SYSTEM_PROMPT = "你是订单售后 ReAct Agent。每步只输出严格 JSON，不要 markdown。"
            + "字段：thought（简短中文推理）；"
            + "action（取值 get_order|retrieve_policy|evaluate_refund_policy|create_approval_task|"
            + "submit_refund|get_refund_status|update_shipping_address|finish）；"
            + "args（工具入参 JSON 对象，如 order_id/query/shop_id/order_date/amount_cents/reason/rule_code/approval_id/new_address）；"
            + "final_answer（仅 action=finish 时提供给用户的最终中文答复）。"
            + "写操作由服务端 PolicyGuard 强校验，禁止伪造审批单或绕过政策。隐私已脱敏，不要复原。";

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final ChatClient chatClient;
    private final ChatClient reactChatClient;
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
        this.reactChatClient = ChatClient.builder(chatModel)
                .defaultSystem(REACT_SYSTEM_PROMPT)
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
        Usage usage = extractUsage(response);
        JsonNode json = parseJson(content);
        String intent = json.path("intent").asText("OTHER").trim().toUpperCase(Locale.ROOT);
        Long amount = parseAmountCents(json.get("amount_cents"));
        String reason = json.path("reason").asText("");
        String policyQuery = json.path("policy_query").asText(message == null ? "" : message);
        if (policyQuery.isBlank()) {
            policyQuery = message == null ? "" : message;
        }
        String newAddress = null;
        if (json.hasNonNull("new_address")) {
            newAddress = json.get("new_address").asText("").trim();
        } else if (json.hasNonNull("newAddress")) {
            newAddress = json.get("newAddress").asText("").trim();
        }
        if (newAddress != null && newAddress.isBlank()) {
            newAddress = null;
        }
        return new Proposal(intent, amount, reason, policyQuery, newAddress, usage, "real");
    }

    @Override
    public ReactAction reactStep(String message, String scratchpad, LlmCallContext callContext) {
        String userPrompt = "用户请求：" + (message == null ? "" : message)
                + "\n推理与工具观测记录：\n" + (scratchpad == null ? "" : scratchpad);
        ChatClient.ChatClientRequestSpec request = reactChatClient.prompt().user(userPrompt);
        if (callContext != null) {
            request = request.advisors(spec -> spec.param(LlmCallContext.CONTEXT_KEY, callContext));
        }
        ChatResponse response = request.call().chatResponse();
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            throw new IllegalStateException("LLM returned no content");
        }
        String content = response.getResult().getOutput().getText();
        Usage usage = extractUsage(response);
        JsonNode json = parseJson(content);
        String thought = json.path("thought").asText("");
        String action = json.path("action").asText("finish").trim();
        Map<String, Object> args = Map.of();
        JsonNode argsNode = json.get("args");
        if (argsNode != null && argsNode.isObject()) {
            args = objectMapper.convertValue(argsNode, MAP_TYPE);
        }
        String finalAnswer = json.hasNonNull("final_answer") ? json.get("final_answer").asText("") : "";
        return new ReactAction(thought, action, args, finalAnswer, usage, "real");
    }

    private Usage extractUsage(ChatResponse response) {
        org.springframework.ai.chat.metadata.Usage usage = response.getMetadata() == null
                ? null : response.getMetadata().getUsage();
        int promptTokens = usage == null || usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        int completionTokens = usage == null || usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        return new Usage(promptTokens, completionTokens);
    }

    private Long parseAmountCents(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            return node.longValue();
        }
        if (node.isFloatingPointNumber()) {
            BigDecimal value = node.decimalValue();
            if (value.stripTrailingZeros().scale() > 0) {
                return 0L;
            }
            try {
                return value.longValueExact();
            } catch (ArithmeticException overflow) {
                return value.signum() < 0 ? Long.MIN_VALUE : Long.MAX_VALUE;
            }
        }
        if (node.isTextual()) {
            String text = node.asText("").trim();
            if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
                return null;
            }
            try {
                BigDecimal value = new BigDecimal(text);
                if (value.stripTrailingZeros().scale() > 0) {
                    return 0L;
                }
                return value.longValueExact();
            } catch (NumberFormatException ignored) {
                return null;
            } catch (ArithmeticException overflow) {
                return text.startsWith("-") ? Long.MIN_VALUE : Long.MAX_VALUE;
            }
        }
        return null;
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
