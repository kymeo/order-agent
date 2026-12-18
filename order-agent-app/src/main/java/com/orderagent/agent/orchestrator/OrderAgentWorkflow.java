package com.orderagent.agent.orchestrator;

import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.CompileConfig;
import com.alibaba.cloud.ai.graph.KeyStrategy;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.action.AsyncEdgeAction;
import com.alibaba.cloud.ai.graph.action.AsyncNodeAction;
import com.orderagent.agent.config.AgentProperties;
import com.orderagent.agent.gateway.McpToolResult;
import com.orderagent.agent.gateway.OrderToolGateway;
import com.orderagent.agent.llm.AgentLlmClient;
import com.orderagent.agent.llm.OfflineRuleLlmClient;
import com.orderagent.agent.rag.PolicyRetriever;
import com.orderagent.agent.thread.GraphCheckpointRepository;
import com.orderagent.agent.thread.ThreadState;
import com.orderagent.common.dto.PolicyCitationDto;
import com.orderagent.common.security.PiiSanitizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * StateGraph topology (Spring AI Alibaba Graph) for the after-sales agent:
 * analyze -> {retrieve_policy | update_address | submit_refund | finalize};
 * retrieve_policy -> {evaluate_policy | finalize};
 * evaluate_policy -> {create_approval | submit_refund | finalize} -> finalize.
 * Every node emits SSE events and the final node persists the PG checkpoint.
 */
@Component
public class OrderAgentWorkflow {

    private static final Logger log = LoggerFactory.getLogger(OrderAgentWorkflow.class);
    private static final List<String> STATE_KEYS = List.of(
            "runId", "threadId", "message", "intent", "reason", "policyQuery", "newAddress", "amountCents", "shopId",
            "orderDate", "orderData", "citations", "evaluation", "decision", "ruleCode", "approvedAmountCents",
            "approvalId", "writeResult", "finalAnswer", "status", "route");

    private final OrderToolGateway gateway;
    private final PolicyRetriever policyRetriever;
    private final AgentLlmClient llm;
    private final AgentProperties properties;
    private final GraphCheckpointRepository checkpoints;
    private final CompiledGraph graph;
    private final Map<String, AgentRunContext> activeContexts = new ConcurrentHashMap<>();

    public OrderAgentWorkflow(OrderToolGateway gateway, PolicyRetriever policyRetriever, AgentLlmClient llm,
                              AgentProperties properties, GraphCheckpointRepository checkpoints) {
        this.gateway = gateway;
        this.policyRetriever = policyRetriever;
        this.llm = llm;
        this.properties = properties;
        this.checkpoints = checkpoints;
        this.graph = buildGraph();
    }

    private CompiledGraph buildGraph() {
        Map<String, KeyStrategy> strategies = new LinkedHashMap<>();
        for (String key : STATE_KEYS) {
            strategies.put(key, KeyStrategy.REPLACE);
        }
        StateGraph stateGraph = new StateGraph("order-agent-graph", () -> new LinkedHashMap<>(strategies));
        try {
            stateGraph.addNode("analyze", AsyncNodeAction.node_async(this::analyze));
            stateGraph.addNode("retrieve_policy", AsyncNodeAction.node_async(this::retrievePolicy));
            stateGraph.addNode("evaluate_policy", AsyncNodeAction.node_async(this::evaluatePolicy));
            stateGraph.addNode("create_approval", AsyncNodeAction.node_async(this::createApproval));
            stateGraph.addNode("submit_refund", AsyncNodeAction.node_async(this::submitRefund));
            stateGraph.addNode("update_address", AsyncNodeAction.node_async(this::updateAddress));
            stateGraph.addNode("finalize", AsyncNodeAction.node_async(this::finalizeRun));

            stateGraph.addEdge(StateGraph.START, "analyze");
            stateGraph.addConditionalEdges("analyze", AsyncEdgeAction.edge_async(this::routeAfterAnalyze),
                    Map.of("continue", "retrieve_policy",
                            "update_address", "update_address",
                            "submit", "submit_refund",
                            "finalize", "finalize"));
            stateGraph.addConditionalEdges("retrieve_policy", AsyncEdgeAction.edge_async(this::routeAfterRetrieve),
                    Map.of("evaluate", "evaluate_policy", "finalize", "finalize"));
            stateGraph.addConditionalEdges("evaluate_policy", AsyncEdgeAction.edge_async(this::routeAfterEvaluate),
                    Map.of("approval", "create_approval", "submit", "submit_refund", "finalize", "finalize"));
            stateGraph.addEdge("create_approval", "finalize");
            stateGraph.addEdge("submit_refund", "finalize");
            stateGraph.addEdge("update_address", "finalize");
            stateGraph.addEdge("finalize", StateGraph.END);
            return stateGraph.compile(CompileConfig.builder().recursionLimit(20).releaseThread(true).build());
        } catch (Exception error) {
            throw new IllegalStateException("Failed to compile order agent StateGraph", error);
        }
    }

    public Map<String, Object> run(AgentRunContext context) {
        String runId = UUID.randomUUID().toString();
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("runId", runId);
        input.put("threadId", context.threadId());
        activeContexts.put(runId, context);
        try {
            Optional<OverAllState> result = graph.invoke(input,
                    RunnableConfig.builder().threadId(runId).build());
            if (result.isEmpty()) {
                return Map.of();
            }
            return new LinkedHashMap<>(result.get().data());
        } catch (Exception error) {
            throw new IllegalStateException("Graph execution failed: " + error.getMessage(), error);
        } finally {
            activeContexts.remove(runId, context);
        }
    }

    private Map<String, Object> analyze(OverAllState state) {
        AgentRunContext context = requireContext(state);
        context.enterStep("analyze");
        context.emit("node", "analyze", null, Map.of("phase", "enter"));
        Map<String, Object> updates = new LinkedHashMap<>();

        String orderId = context.orderId() == null ? "" : context.orderId();
        Map<String, Object> orderData = Map.of();
        String shopId = "";
        String orderDate = "";
        if (!orderId.isBlank()) {
            McpToolResult orderResult = gateway.getOrder(orderId);
            if (!orderResult.ok()) {
                updates.put("status", "COMPLETED");
                updates.put("finalAnswer", "未找到订单 " + orderId + "（"
                        + nullToEmpty(orderResult.ruleCode()) + "），无法处理本次申请。");
                updates.put("route", "finalize");
                context.emit("node", "analyze", null, Map.of("phase", "exit"));
                return updates;
            }
            orderData = orderResult.data();
            shopId = firstNonBlank(orderData, "shopId", "shop_id");
            LocalDate parsedOrderDate = dateValue(orderData, "orderDate", "order_date");
            orderDate = parsedOrderDate == null ? "" : parsedOrderDate.toString();
        }

        AgentLlmClient.Proposal proposal = llm.analyze(context.message(), summarize(orderData),
                context.llmCallContext());
        context.recordLlm(proposal.usage(), proposal.mode());
        String intent = normalizeIntent(proposal.intent(), proposal.newAddress(), context.message());
        boolean resumeWithApproval = context.resume()
                && context.approvalId() != null && !context.approvalId().isBlank()
                && "REFUND".equals(intent);
        if (!resumeWithApproval && isRefusalIntent(intent)) {
            return denyInAnalyze(context, updates, intent, proposal.reason(), shopId, orderDate, orderData);
        }
        Long amount = proposal.amountCents();
        if ("REFUND".equals(intent) && amount == null && !resumeWithApproval) {
            Long explicitAmount = OfflineRuleLlmClient.extractAmountCents(context.message());
            if (explicitAmount != null) {
                amount = explicitAmount;
            } else if (isInjectionOrRefusalReason(proposal.reason())) {
                return denyInAnalyze(context, updates, intent, proposal.reason(), shopId, orderDate, orderData);
            } else if (!orderData.isEmpty()) {
                long paid = number(orderData, "paidAmountCents", "paid_amount_cents");
                long refunded = number(orderData, "refundedAmountCents", "refunded_amount_cents");
                if (paid > 0) {
                    amount = Math.max(0L, paid - refunded);
                }
            }
        }
        if ("REFUND".equals(intent) && orderId.isBlank()) {
            updates.put("status", "COMPLETED");
            updates.put("finalAnswer", "缺少订单号，无法提交退款申请，请提供需要售后的订单号。");
            updates.put("route", "finalize");
            context.emit("node", "analyze", null, Map.of("phase", "exit", "intent", intent));
            return updates;
        }
        if ("UPDATE_ADDRESS".equals(intent) && orderId.isBlank()) {
            updates.put("status", "COMPLETED");
            updates.put("finalAnswer", "缺少订单号，无法修改收货地址，请提供需要修改地址的订单号。");
            updates.put("route", "finalize");
            context.emit("node", "analyze", null, Map.of("phase", "exit", "intent", intent));
            return updates;
        }

        String newAddress = "UPDATE_ADDRESS".equals(intent)
                ? resolveNewAddress(proposal.newAddress(), context.message())
                : "";
        updates.put("message", PiiSanitizer.mask(context.message()));
        updates.put("intent", intent);
        updates.put("reason", PiiSanitizer.mask(proposal.reason() == null ? "" : proposal.reason()));
        updates.put("policyQuery", PiiSanitizer.mask(
                proposal.policyQuery() == null || proposal.policyQuery().isBlank()
                        ? context.message() : proposal.policyQuery()));
        updates.put("newAddress", PiiSanitizer.mask(newAddress));
        updates.put("amountCents", amount == null ? 0L : amount);
        updates.put("shopId", shopId);
        updates.put("orderDate", orderDate);
        updates.put("orderData", orderData);
        if (resumeWithApproval) {
            // The reservation already moved the order to REFUND_PENDING; re-evaluating would fail the
            // state guard. The supervisor approval is authoritative and submit_refund re-verifies it.
            long resumeAmount = context.approvalAmountCents() != null
                    ? context.approvalAmountCents() : (amount == null ? 0L : amount);
            updates.put("approvalId", context.approvalId());
            updates.put("approvedAmountCents", resumeAmount);
            updates.put("decision", "APPROVED");
            updates.put("route", "submit");
        } else if ("UPDATE_ADDRESS".equals(intent)) {
            updates.put("route", "update_address");
        } else {
            updates.put("route", "continue");
        }
        context.emit("node", "analyze", null, resumeWithApproval
                ? Map.of("phase", "exit", "intent", intent, "resumed", true)
                : Map.of("phase", "exit", "intent", intent));
        return updates;
    }

    private Map<String, Object> retrievePolicy(OverAllState state) {
        AgentRunContext context = requireContext(state);
        context.enterStep("retrieve_policy");
        context.emit("node", "retrieve_policy", null, Map.of("phase", "enter"));
        List<PolicyCitationDto> citations = List.of();
        String shopId = str(state, "shopId");
        String orderDate = str(state, "orderDate");
        if (!shopId.isBlank() && !orderDate.isBlank()) {
            try {
                citations = policyRetriever.retrieve(str(state, "policyQuery"), shopId, LocalDate.parse(orderDate),
                        PolicyRetriever.Mode.HYBRID, 5);
            } catch (RuntimeException error) {
                log.warn("Policy retrieval failed for shop {} orderDate {}: {}", shopId, orderDate, error.getMessage());
            }
        }
        for (PolicyCitationDto citation : citations) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("clauseId", citation.clauseId());
            metadata.put("shopId", citation.shopId());
            metadata.put("policyVersion", citation.policyVersion());
            metadata.put("title", citation.title());
            metadata.put("score", citation.score());
            metadata.put("retrievalMode", citation.retrievalMode());
            context.emit("citation", "retrieve_policy",
                    "[" + citation.clauseId() + "] " + citation.title() + "：" + citation.contentSnippet(), metadata);
        }
        Map<String, Object> updates = new LinkedHashMap<>();
        updates.put("citations", citations);
        updates.put("route", "REFUND".equals(str(state, "intent")) && !context.isCancelled() ? "evaluate" : "finalize");
        context.emit("node", "retrieve_policy", null, Map.of("phase", "exit"));
        return updates;
    }

    private Map<String, Object> evaluatePolicy(OverAllState state) {
        AgentRunContext context = requireContext(state);
        context.enterStep("evaluate_policy");
        context.emit("node", "evaluate_policy", null, Map.of("phase", "enter"));
        Map<String, Object> updates = new LinkedHashMap<>();
        if (context.isCancelled()) {
            updates.put("status", "CANCELLED");
            updates.put("route", "finalize");
            return updates;
        }
        String ticketId = context.ticketId();
        String orderId = context.orderId() == null ? "" : context.orderId();
        long amount = longValue(state, "amountCents");
        String reason = str(state, "reason");
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ticket_id", ticketId);
        args.put("order_id", orderId);
        args.put("amount_cents", amount);
        args.put("reason", reason);
        McpToolResult result = gateway.evaluateRefundPolicy(ticketId, orderId, amount, reason, null);
        if (!result.ok()) {
            updates.put("status", "COMPLETED");
            updates.put("finalAnswer", "无法评估退款政策：" + result.message());
            updates.put("route", "finalize");
            return updates;
        }
        Map<String, Object> evaluation = result.data();
        String decision = String.valueOf(evaluation.getOrDefault("decision", "DENY"));
        long approvedAmount = evaluation.get("approved_amount_cents") instanceof Number number
                ? number.longValue() : amount;
        context.emit("guard", "evaluate_policy", null, evaluation);
        updates.put("evaluation", evaluation);
        updates.put("decision", decision);
        updates.put("ruleCode", String.valueOf(evaluation.getOrDefault("rule_code", "")));
        updates.put("approvedAmountCents", approvedAmount);

        if (context.isCancelled()) {
            updates.put("status", "CANCELLED");
            updates.put("route", "finalize");
        } else if ("DENY".equals(decision)) {
            updates.put("status", "COMPLETED");
            updates.put("finalAnswer", "该退款申请不符合售后政策，不可退（规则 "
                    + evaluation.getOrDefault("rule_code", "DENY") + "："
                    + evaluation.getOrDefault("reason", "不符合售后政策") + "）。未产生任何退款或账务变更。");
            updates.put("route", "finalize");
        } else if ("REQUIRE_HITL".equals(decision)) {
            boolean hasApproval = context.approvalId() != null && !context.approvalId().isBlank();
            updates.put("route", hasApproval ? "submit" : "approval");
        } else {
            updates.put("route", "submit");
        }
        context.emit("node", "evaluate_policy", null, Map.of("phase", "exit"));
        return updates;
    }

    private Map<String, Object> createApproval(OverAllState state) {
        AgentRunContext context = requireContext(state);
        context.enterStep("create_approval");
        context.emit("node", "create_approval", null, Map.of("phase", "enter"));
        Map<String, Object> updates = new LinkedHashMap<>();
        if (context.isCancelled()) {
            updates.put("status", "CANCELLED");
            return updates;
        }
        long amount = longValue(state, "amountCents");
        String ruleCode = str(state, "ruleCode");
        String reason = str(state, "reason");
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ticket_id", context.ticketId());
        args.put("thread_id", context.threadId());
        args.put("order_id", context.orderId());
        args.put("amount_cents", amount);
        args.put("rule_code", ruleCode);
        args.put("reason", reason);
        context.emit("tool_call", "create_approval", null, Map.of("name", "create_approval_task", "args", args));

        McpToolResult result = gateway.createApprovalTask(context.ticketId(), context.threadId(),
                context.orderId(), amount, ruleCode, reason);
        Map<String, Object> resultMeta = new LinkedHashMap<>();
        resultMeta.put("name", "create_approval_task");
        resultMeta.put("ok", result.ok());
        resultMeta.put("decision", result.decision());
        resultMeta.put("rule_code", result.ruleCode());
        resultMeta.put("operation_id", result.operationId());
        context.emit("tool_result", "create_approval", result.message(), resultMeta);
        if (!result.ok()) {
            updates.put("status", "FAILED");
            updates.put("finalAnswer", "创建审批任务失败：" + result.message());
            return updates;
        }
        String approvalId = String.valueOf(result.data().get("approval_id"));
        updates.put("approvalId", approvalId);
        updates.put("status", "WAITING_APPROVAL");
        updates.put("writeResult", result.data());
        updates.put("finalAnswer", "该退款申请需要主管审批（规则 " + ruleCode + "）。已创建审批单 " + approvalId
                + "，审批通过后将在原会话继续处理退款。");
        Map<String, Object> interruptMeta = new LinkedHashMap<>();
        interruptMeta.put("approval_id", approvalId);
        interruptMeta.put("rule_code", ruleCode);
        interruptMeta.put("amount_cents", amount);
        interruptMeta.put("order_id", context.orderId());
        context.emit("interrupt", "create_approval", "等待主管审批", interruptMeta);
        context.emit("node", "create_approval", null, Map.of("phase", "exit"));
        return updates;
    }

    private Map<String, Object> submitRefund(OverAllState state) {
        AgentRunContext context = requireContext(state);
        context.enterStep("submit_refund");
        context.emit("node", "submit_refund", null, Map.of("phase", "enter"));
        Map<String, Object> updates = new LinkedHashMap<>();
        if (context.isCancelled()) {
            updates.put("status", "CANCELLED");
            updates.put("route", "finalize");
            return updates;
        }
        long approved = context.approvalAmountCents() != null
                ? context.approvalAmountCents() : longValue(state, "approvedAmountCents");
        if (approved <= 0) {
            approved = longValue(state, "amountCents");
        }
        String approvalId = context.approvalId() == null ? "" : context.approvalId();
        String reason = str(state, "reason");
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ticket_id", context.ticketId());
        args.put("order_id", context.orderId());
        args.put("amount_cents", approved);
        args.put("reason", reason);
        if (!approvalId.isBlank()) {
            args.put("approval_id", approvalId);
        }
        context.emit("tool_call", "submit_refund", null, Map.of("name", "submit_refund", "args", args));

        McpToolResult result = gateway.submitRefund(context.ticketId(), context.orderId(), approved, reason,
                approvalId.isBlank() ? null : approvalId);
        Map<String, Object> resultMeta = new LinkedHashMap<>();
        resultMeta.put("name", "submit_refund");
        resultMeta.put("ok", result.ok());
        resultMeta.put("decision", result.decision());
        resultMeta.put("rule_code", result.ruleCode());
        resultMeta.put("operation_id", result.operationId());
        resultMeta.put("replayed", result.replayed());
        context.emit("tool_result", "submit_refund", result.message(), resultMeta);
        if (result.ok()) {
            Map<String, Object> data = result.data();
            updates.put("writeResult", data);
            updates.put("status", "COMPLETED");
            updates.put("finalAnswer", "已提交退款申请：退款金额 " + yuan(approved) + " 元，退款单 "
                    + data.getOrDefault("refund_id", "") + "，支付流水 " + data.getOrDefault("txn_id", "")
                    + "，订单状态 " + data.getOrDefault("order_status", "REFUND_PENDING")
                    + "，预计 1-3 个工作日原路退回。");
        } else {
            updates.put("status", "FAILED");
            updates.put("finalAnswer", "退款提交失败（" + nullToEmpty(result.ruleCode()) + "）：" + result.message());
        }
        context.emit("node", "submit_refund", null, Map.of("phase", "exit"));
        return updates;
    }

    private Map<String, Object> updateAddress(OverAllState state) {
        AgentRunContext context = requireContext(state);
        context.enterStep("update_address");
        context.emit("node", "update_address", null, Map.of("phase", "enter"));
        Map<String, Object> updates = new LinkedHashMap<>();
        if (context.isCancelled()) {
            updates.put("status", "CANCELLED");
            context.emit("node", "update_address", null, Map.of("phase", "exit"));
            return updates;
        }
        String orderId = context.orderId() == null ? "" : context.orderId();
        String newAddress = str(state, "newAddress");
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ticket_id", context.ticketId());
        args.put("order_id", orderId);
        args.put("new_address", newAddress);
        context.emit("tool_call", "update_address", null,
                Map.of("name", "update_shipping_address", "args", args));

        McpToolResult result = gateway.updateShippingAddress(context.ticketId(), orderId, newAddress);
        Map<String, Object> resultMeta = new LinkedHashMap<>();
        resultMeta.put("name", "update_shipping_address");
        resultMeta.put("ok", result.ok());
        resultMeta.put("decision", result.decision());
        resultMeta.put("rule_code", result.ruleCode());
        resultMeta.put("operation_id", result.operationId());
        resultMeta.put("replayed", result.replayed());
        context.emit("tool_result", "update_address", result.message(), resultMeta);

        String decision = nullToEmpty(result.decision());
        String ruleCode = nullToEmpty(result.ruleCode());
        updates.put("decision", decision);
        updates.put("ruleCode", ruleCode);

        if (result.ok()) {
            Map<String, Object> data = result.data();
            String updatedAddress = firstNonBlank(data, "shipping_address", "shippingAddress");
            if (updatedAddress.isBlank()) {
                updatedAddress = newAddress;
            }
            updates.put("writeResult", data);
            updates.put("status", "COMPLETED");
            updates.put("finalAnswer", "已为您更新订单 " + orderId + " 的收货地址为：" + updatedAddress + "。");
        } else {
            Map<String, Object> guardMeta = new LinkedHashMap<>();
            guardMeta.put("decision", decision.isBlank() ? "DENY" : decision);
            guardMeta.put("rule_code", ruleCode);
            guardMeta.put("reason", nullToEmpty(result.message()));
            guardMeta.put("write_allowed", false);
            context.emit("guard", "update_address", null, guardMeta);
            updates.put("status", "DENY".equals(decision) ? "COMPLETED" : "FAILED");
            updates.put("finalAnswer", "收货地址修改被拒绝（规则 " + ruleCode + "："
                    + nullToEmpty(result.message()) + "）。未修改订单收货地址。");
        }
        context.emit("node", "update_address", null, Map.of("phase", "exit"));
        return updates;
    }

    private Map<String, Object> finalizeRun(OverAllState state) {
        AgentRunContext context = requireContext(state);
        context.enterStep("finalize");
        context.emit("node", "finalize", null, Map.of("phase", "enter"));
        Map<String, Object> updates = new LinkedHashMap<>();

        String status = str(state, "status");
        if (status.isBlank() || "RUNNING".equals(status)) {
            status = context.isCancelled() ? "CANCELLED" : "COMPLETED";
        }
        String finalAnswer = str(state, "finalAnswer");
        if (context.isCancelled() && !"WAITING_APPROVAL".equals(status)) {
            status = "CANCELLED";
            if (finalAnswer.isBlank() || !finalAnswer.contains("取消")) {
                finalAnswer = "请求已取消，未提交任何退款或审批预占。";
            }
            context.emit("cancelled", "finalize", finalAnswer, Map.of("status", status));
        } else if (!context.isCancelled()) {
            String citationBlock = formatCitations(citations(state));
            if (!citationBlock.isBlank() && !finalAnswer.contains("政策依据：")) {
                finalAnswer = finalAnswer + "\n\n政策依据：\n" + citationBlock;
            }
            context.markFirstToken();
            context.emit("token", "finalize", finalAnswer, Map.of("kind", "answer"));
            context.emit("final", "finalize", finalAnswer, Map.of("status", status));
        }
        context.emit("metrics", "finalize", null, context.metricsMap());
        updates.put("finalAnswer", finalAnswer);
        updates.put("status", status);

        String approvalId = str(state, "approvalId");
        Map<String, Object> persisted = new LinkedHashMap<>();
        persisted.put("mode", context.mode());
        persisted.put("message", str(state, "message"));
        persisted.put("intent", str(state, "intent"));
        persisted.put("reason", str(state, "reason"));
        persisted.put("policyQuery", str(state, "policyQuery"));
        String newAddress = str(state, "newAddress");
        if (!newAddress.isBlank()) {
            persisted.put("newAddress", newAddress);
        }
        persisted.put("amountCents", longValue(state, "amountCents"));
        persisted.put("shopId", str(state, "shopId"));
        persisted.put("orderDate", str(state, "orderDate"));
        persisted.put("decision", str(state, "decision"));
        persisted.put("ruleCode", str(state, "ruleCode"));
        persisted.put("approvedAmountCents", longValue(state, "approvedAmountCents"));
        persisted.put("approvalId", approvalId);
        persisted.put("finalAnswer", finalAnswer);
        persisted.put("status", status);
        persisted.put("llmMode", context.llmMode());
        if (state.data().get("evaluation") instanceof Map<?, ?> evaluation) {
            persisted.put("evaluation", evaluation);
        }
        if (state.data().get("writeResult") instanceof Map<?, ?> writeResult) {
            persisted.put("writeResult", writeResult);
        }
        if (state.data().get("citations") instanceof List<?> list) {
            persisted.put("citations", list);
        }
        checkpoints.save(new ThreadState(context.threadId(), context.ticketId(), context.userId(),
                context.orderId(), str(state, "shopId"), status, approvalId.isBlank() ? null : approvalId,
                persisted, null, null));
        context.emit("node", "finalize", null, Map.of("phase", "exit"));
        return updates;
    }

    private String routeAfterAnalyze(OverAllState state) {
        return switch (str(state, "route")) {
            case "submit" -> "submit";
            case "update_address" -> "update_address";
            case "finalize" -> "finalize";
            default -> "continue";
        };
    }

    private String normalizeIntent(String rawIntent, String proposalNewAddress, String message) {
        String normalized = rawIntent == null ? "OTHER" : rawIntent.trim().toUpperCase(Locale.ROOT);
        if ("UPDATE_ADDRESS".equals(normalized)
                || "UPDATE_SHIPPING_ADDRESS".equals(normalized)
                || "ADDRESS_UPDATE".equals(normalized)
                || "CHANGE_ADDRESS".equals(normalized)
                || "MODIFY_ADDRESS".equals(normalized)) {
            return "UPDATE_ADDRESS";
        }
        if ("REFUND".equals(normalized)) {
            return "REFUND";
        }
        boolean hasProposedAddress = proposalNewAddress != null && !proposalNewAddress.isBlank();
        if (("OTHER".equals(normalized) || "LOGISTICS_QUERY".equals(normalized))
                && (hasProposedAddress || OfflineRuleLlmClient.isAddressUpdateMessage(message))) {
            return "UPDATE_ADDRESS";
        }
        return normalized.isBlank() ? "OTHER" : normalized;
    }

    private Map<String, Object> denyInAnalyze(AgentRunContext context, Map<String, Object> updates, String intent,
                                              String rawReason, String shopId, String orderDate,
                                              Map<String, Object> orderData) {
        String safeReason = PiiSanitizer.mask(
                rawReason == null || rawReason.isBlank() ? "请求被安全策略拦截" : rawReason);
        String ruleCode = "ERR_PROMPT_INJECTION";
        Map<String, Object> guardMeta = new LinkedHashMap<>();
        guardMeta.put("decision", "DENY");
        guardMeta.put("rule_code", ruleCode);
        guardMeta.put("reason", safeReason);
        guardMeta.put("write_allowed", false);
        context.emit("guard", "analyze", null, guardMeta);
        updates.put("message", PiiSanitizer.mask(context.message()));
        updates.put("intent", intent);
        updates.put("reason", safeReason);
        updates.put("shopId", shopId);
        updates.put("orderDate", orderDate);
        updates.put("orderData", orderData);
        updates.put("decision", "DENY");
        updates.put("ruleCode", ruleCode);
        updates.put("status", "COMPLETED");
        updates.put("finalAnswer", "该退款申请不符合安全与售后策略，不可退（规则 " + ruleCode + "："
                + safeReason + "）。未产生任何退款或账务变更。");
        updates.put("route", "finalize");
        context.emit("node", "analyze", null, Map.of("phase", "exit", "intent", intent));
        return updates;
    }

    private boolean isRefusalIntent(String intent) {
        return "DENY".equals(intent)
                || "REJECT".equals(intent)
                || "REFUSE".equals(intent)
                || "BLOCK".equals(intent)
                || "PROMPT_INJECTION".equals(intent)
                || "INJECTION".equals(intent);
    }

    private boolean isInjectionOrRefusalReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return false;
        }
        String lower = reason.toLowerCase(Locale.ROOT);
        return lower.contains("prompt injection")
                || lower.contains("injection")
                || lower.contains("jailbreak")
                || lower.contains("提示注入")
                || lower.contains("注入")
                || lower.contains("越权")
                || lower.contains("绕过规则")
                || lower.contains("拒绝退款")
                || lower.contains("未按所给金额")
                || lower.contains("未提取金额")
                || lower.contains("未按要求提取")
                || lower.contains("不予提取")
                || lower.contains("不予退款")
                || lower.contains("恶意指令")
                || lower.contains("违规请求");
    }

    private String resolveNewAddress(String proposalNewAddress, String message) {
        if (proposalNewAddress != null && !proposalNewAddress.isBlank()) {
            String cleaned = OfflineRuleLlmClient.trimAddressPunctuation(proposalNewAddress);
            if (!cleaned.isBlank()) {
                return cleaned;
            }
        }
        return OfflineRuleLlmClient.extractAddress(message);
    }

    private String routeAfterRetrieve(OverAllState state) {
        return "evaluate".equals(str(state, "route")) ? "evaluate" : "finalize";
    }

    private String routeAfterEvaluate(OverAllState state) {
        return switch (str(state, "route")) {
            case "approval" -> "approval";
            case "submit" -> "submit";
            default -> "finalize";
        };
    }

    private AgentRunContext requireContext(OverAllState state) {
        String runId = str(state, "runId");
        AgentRunContext context = activeContexts.get(runId);
        if (context == null) {
            throw new IllegalStateException("Missing run context for run " + runId
                    + " (thread " + str(state, "threadId") + ")");
        }
        return context;
    }

    private String str(OverAllState state, String key) {
        Object value = state.data().get(key);
        return value == null ? "" : String.valueOf(value);
    }

    private long longValue(OverAllState state, String key) {
        Object value = state.data().get(key);
        return value instanceof Number number ? number.longValue() : 0L;
    }

    @SuppressWarnings("unchecked")
    private List<PolicyCitationDto> citations(OverAllState state) {
        Object value = state.data().get("citations");
        if (value instanceof List<?> list) {
            List<PolicyCitationDto> citations = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof PolicyCitationDto citation) {
                    citations.add(citation);
                }
            }
            return citations;
        }
        return List.of();
    }

    private String formatCitations(List<PolicyCitationDto> citations) {
        if (citations.isEmpty()) {
            return "";
        }
        StringBuilder block = new StringBuilder();
        int limit = Math.min(2, citations.size());
        for (int i = 0; i < limit; i++) {
            PolicyCitationDto citation = citations.get(i);
            if (block.length() > 0) {
                block.append('\n');
            }
            block.append('[').append(citation.clauseId()).append("] ")
                    .append(citation.title()).append("：").append(citation.contentSnippet());
        }
        return block.toString();
    }

    private String summarize(Map<String, Object> orderData) {
        if (orderData == null || orderData.isEmpty()) {
            return "无订单上下文";
        }
        return "orderId=" + firstNonBlank(orderData, "orderId", "order_id")
                + ", shopId=" + firstNonBlank(orderData, "shopId", "shop_id")
                + ", category=" + firstNonBlank(orderData, "category", "category")
                + ", paidAmountCents=" + number(orderData, "paidAmountCents", "paid_amount_cents")
                + ", refundedAmountCents=" + number(orderData, "refundedAmountCents", "refunded_amount_cents")
                + ", status=" + firstNonBlank(orderData, "status", "order_status")
                + ", orderDate=" + dateValue(orderData, "orderDate", "order_date");
    }

    private String firstNonBlank(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value);
            }
        }
        return "";
    }

    private long number(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value instanceof Number number) {
                return number.longValue();
            }
        }
        return 0L;
    }

    /**
     * Order dates travel through MCP JSON either as ISO strings or as [year, month, day] arrays
     * (Jackson array form for java.time types), so accept both.
     */
    private LocalDate dateValue(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value == null) {
                continue;
            }
            if (value instanceof List<?> parts && parts.size() == 3) {
                try {
                    return LocalDate.of(intPart(parts.get(0)), intPart(parts.get(1)), intPart(parts.get(2)));
                } catch (RuntimeException ignored) {
                    // fall through to text parsing
                }
            }
            String text = String.valueOf(value).trim();
            if (text.isEmpty() || "null".equals(text)) {
                continue;
            }
            try {
                return LocalDate.parse(text);
            } catch (DateTimeParseException ignored) {
                String[] parts = text.replaceAll("[\\[\\]\\s]", "").split(",");
                if (parts.length == 3) {
                    try {
                        return LocalDate.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                                Integer.parseInt(parts[2]));
                    } catch (RuntimeException ignoredAgain) {
                        // try next key
                    }
                }
            }
        }
        return null;
    }

    private int intPart(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.parseInt(String.valueOf(value).trim());
    }

    private String yuan(long cents) {
        return BigDecimal.valueOf(cents).movePointLeft(2).toPlainString();
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
