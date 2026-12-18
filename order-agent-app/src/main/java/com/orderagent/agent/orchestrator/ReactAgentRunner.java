package com.orderagent.agent.orchestrator;

import com.orderagent.agent.advisor.AgentBudgetExceededException;
import com.orderagent.agent.gateway.McpToolResult;
import com.orderagent.agent.gateway.OrderToolGateway;
import com.orderagent.agent.llm.AgentLlmClient;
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

/**
 * Iterative ReAct runner (Thought -> Action -> Observation) for mode=react.
 * Shares the Slice 5b Spring AI CallAdvisor chain in real LLM mode and enforces PolicyGuard
 * physically on every state-mutating tool invocation.
 */
@Component
public class ReactAgentRunner {

    private static final Logger log = LoggerFactory.getLogger(ReactAgentRunner.class);

    private final OrderToolGateway gateway;
    private final PolicyRetriever policyRetriever;
    private final AgentLlmClient llm;
    private final GraphCheckpointRepository checkpoints;

    public ReactAgentRunner(OrderToolGateway gateway, PolicyRetriever policyRetriever,
                            AgentLlmClient llm, GraphCheckpointRepository checkpoints) {
        this.gateway = gateway;
        this.policyRetriever = policyRetriever;
        this.llm = llm;
        this.checkpoints = checkpoints;
    }

    public Map<String, Object> run(AgentRunContext context) {
        StringBuilder scratchpad = initScratchpad(context);
        String shopId = "";
        String orderDate = "";
        List<PolicyCitationDto> citations = new ArrayList<>();
        Map<String, Object> evaluation = null;
        String decision = "";
        String ruleCode = "";
        long requestedAmountCents = 0L;
        long approvedAmountCents = context.approvalAmountCents() == null ? 0L : context.approvalAmountCents();
        String approvalId = context.approvalId() == null ? "" : context.approvalId();
        Map<String, Object> writeResult = null;
        String status = "RUNNING";
        String finalAnswer = "";

        boolean resumeApproved = context.resume()
                && !approvalId.isBlank()
                && approvedAmountCents > 0;

        try {
            if (resumeApproved) {
                if (context.isCancelled()) {
                    status = "CANCELLED";
                } else {
                    String stepNode = "react_step_1";
                    context.enterStep(stepNode);
                    context.recordLlm(null, llm.mode());
                    context.emit("node", stepNode, null,
                            Map.of("phase", "enter", "mode", context.mode(), "resumed", true));
                    String orderId = nullToEmpty(context.orderId());
                    if (!orderId.isBlank()) {
                        McpToolResult orderResult = gateway.getOrder(orderId);
                        if (orderResult.ok()) {
                            Map<String, Object> data = orderResult.data();
                            shopId = firstNonBlank(data, "shopId", "shop_id");
                            LocalDate parsed = dateValue(data, "orderDate", "order_date");
                            orderDate = parsed == null ? "" : parsed.toString();
                        }
                    }
                    if (context.isCancelled()) {
                        status = "CANCELLED";
                        emitStepExit(context, stepNode, "submit_refund", "主管审批恢复已取消");
                    } else {
                        requestedAmountCents = approvedAmountCents;
                        String reason = nullToEmpty(context.message());
                        Map<String, Object> callArgs = new LinkedHashMap<>();
                        callArgs.put("ticket_id", context.ticketId());
                        callArgs.put("order_id", orderId);
                        callArgs.put("amount_cents", approvedAmountCents);
                        callArgs.put("reason", reason);
                        callArgs.put("approval_id", approvalId);
                        context.emit("tool_call", stepNode, null,
                                Map.of("name", "submit_refund", "args", callArgs));
                        McpToolResult result = gateway.submitRefund(context.ticketId(), orderId,
                                approvedAmountCents, reason, approvalId);
                        emitToolResult(context, stepNode, "submit_refund", result);
                        if (result.ok()) {
                            writeResult = result.data();
                            decision = nullToEmpty(result.decision());
                            ruleCode = nullToEmpty(result.ruleCode());
                            status = "COMPLETED";
                            finalAnswer = "已提交退款申请：退款金额 " + yuan(approvedAmountCents) + " 元，退款单 "
                                    + result.data().getOrDefault("refund_id", "") + "，支付流水 "
                                    + result.data().getOrDefault("txn_id", "")
                                    + "，订单状态 " + result.data().getOrDefault("order_status", "REFUND_PENDING")
                                    + "，预计 1-3 个工作日原路退回。";
                        } else {
                            decision = nullToEmpty(result.decision());
                            ruleCode = nullToEmpty(result.ruleCode());
                            Map<String, Object> guardMeta = new LinkedHashMap<>();
                            guardMeta.put("decision", decision);
                            guardMeta.put("rule_code", ruleCode);
                            guardMeta.put("reason", nullToEmpty(result.message()));
                            guardMeta.put("write_allowed", false);
                            context.emit("guard", stepNode, null, guardMeta);
                            status = "FAILED";
                            finalAnswer = "退款提交失败（" + ruleCode + "）：" + nullToEmpty(result.message());
                        }
                        emitStepExit(context, stepNode, "submit_refund", "主管审批已通过，提交退款并携带审批单号");
                    }
                }
            }
            for (int turn = 1; !resumeApproved; turn++) {
                if (context.isCancelled()) {
                    status = "CANCELLED";
                    break;
                }
                String stepNode = "react_step_" + turn;
                context.enterStep(stepNode);
                context.emit("node", stepNode, null, Map.of("phase", "enter", "mode", context.mode()));

                AgentLlmClient.ReactAction step = llm.reactStep(
                        context.message(), scratchpad.toString(), context.llmCallContext());
                context.recordLlm(step.usage(), step.mode());

                if (context.isCancelled()) {
                    status = "CANCELLED";
                    context.emit("node", stepNode, null, Map.of("phase", "exit", "mode", context.mode()));
                    break;
                }

                String tool = step.action() == null ? "finish" : step.action().trim().toLowerCase(Locale.ROOT);
                Map<String, Object> args = step.args() == null ? Map.of() : step.args();
                scratchpad.append("STEP ").append(turn).append(" ACTION: ").append(tool).append('\n');

                if ("finish".equals(tool)) {
                    finalAnswer = step.finalAnswer() == null ? "" : step.finalAnswer();
                    if ("RUNNING".equals(status)) {
                        status = "COMPLETED";
                    }
                    emitStepExit(context, stepNode, tool, step.thought());
                    break;
                }

                switch (tool) {
                    case "get_order" -> {
                        String orderId = strArg(args, "order_id", context.orderId());
                        context.emit("tool_call", stepNode, null,
                                Map.of("name", "get_order", "args", Map.of("order_id", nullToEmpty(orderId))));
                        McpToolResult result = gateway.getOrder(orderId);
                        emitToolResult(context, stepNode, "get_order", result);
                        if (result.ok()) {
                            Map<String, Object> data = result.data();
                            shopId = firstNonBlank(data, "shopId", "shop_id");
                            LocalDate parsed = dateValue(data, "orderDate", "order_date");
                            orderDate = parsed == null ? "" : parsed.toString();
                            long paid = number(data, "paidAmountCents", "paid_amount_cents");
                            long refunded = number(data, "refundedAmountCents", "refunded_amount_cents");
                            String orderStatus = firstNonBlank(data, "status", "order_status");
                            String category = firstNonBlank(data, "category");
                            scratchpad.append("OBSERVATION[get_order]: ok=true | shop_id=").append(shopId)
                                    .append(" | order_date=").append(orderDate)
                                    .append(" | paid_amount_cents=").append(paid)
                                    .append(" | refunded_amount_cents=").append(refunded)
                                    .append(" | status=").append(orderStatus)
                                    .append(" | category=").append(category).append('\n');
                        } else {
                            scratchpad.append("OBSERVATION[get_order]: ok=false | rule_code=")
                                    .append(nullToEmpty(result.ruleCode()))
                                    .append(" | message=").append(nullToEmpty(result.message())).append('\n');
                        }
                    }
                    case "retrieve_policy" -> {
                        String query = strArg(args, "query", context.message());
                        String sid = strArg(args, "shop_id", shopId);
                        String oDate = strArg(args, "order_date", orderDate);
                        List<PolicyCitationDto> hits = List.of();
                        if (!sid.isBlank() && !oDate.isBlank()) {
                            try {
                                hits = policyRetriever.retrieve(query, sid, LocalDate.parse(oDate),
                                        PolicyRetriever.Mode.HYBRID, 5);
                            } catch (RuntimeException error) {
                                log.warn("ReAct policy retrieval failed for shop {} date {}: {}",
                                        sid, oDate, error.getMessage());
                            }
                        }
                        citations = new ArrayList<>(hits);
                        List<String> clauseIds = new ArrayList<>(hits.size());
                        for (PolicyCitationDto citation : hits) {
                            clauseIds.add(citation.clauseId());
                            Map<String, Object> meta = new LinkedHashMap<>();
                            meta.put("clauseId", citation.clauseId());
                            meta.put("shopId", citation.shopId());
                            meta.put("policyVersion", citation.policyVersion());
                            meta.put("title", citation.title());
                            meta.put("score", citation.score());
                            meta.put("retrievalMode", citation.retrievalMode());
                            context.emit("citation", stepNode,
                                    "[" + citation.clauseId() + "] " + citation.title()
                                            + "：" + citation.contentSnippet(), meta);
                        }
                        scratchpad.append("OBSERVATION[retrieve_policy]: count=").append(hits.size())
                                .append(" | citations=").append(clauseIds).append('\n');
                    }
                    case "evaluate_refund_policy" -> {
                        String orderId = strArg(args, "order_id", context.orderId());
                        long amount = longArg(args, "amount_cents", requestedAmountCents);
                        requestedAmountCents = amount;
                        String reason = strArg(args, "reason", context.message());
                        McpToolResult result = gateway.evaluateRefundPolicy(
                                context.ticketId(), orderId, amount, reason, null);
                        if (result.ok()) {
                            evaluation = result.data();
                            decision = String.valueOf(evaluation.getOrDefault("decision", "DENY"));
                            ruleCode = String.valueOf(evaluation.getOrDefault("rule_code", ""));
                            approvedAmountCents = evaluation.get("approved_amount_cents") instanceof Number num
                                    ? num.longValue() : amount;
                            context.emit("guard", stepNode, null, evaluation);
                            scratchpad.append("OBSERVATION[evaluate_refund_policy]: ok=true | decision=")
                                    .append(decision)
                                    .append(" | rule_code=").append(ruleCode)
                                    .append(" | approved_amount_cents=").append(approvedAmountCents)
                                    .append(" | write_allowed=").append(evaluation.getOrDefault("write_allowed", false))
                                    .append(" | reason=").append(evaluation.getOrDefault("reason", "")).append('\n');
                        } else {
                            scratchpad.append("OBSERVATION[evaluate_refund_policy]: ok=false | rule_code=")
                                    .append(nullToEmpty(result.ruleCode()))
                                    .append(" | message=").append(nullToEmpty(result.message())).append('\n');
                        }
                    }
                    case "create_approval_task" -> {
                        if (context.isCancelled()) {
                            status = "CANCELLED";
                            emitStepExit(context, stepNode, tool, step.thought());
                            break;
                        }
                        String orderId = strArg(args, "order_id", context.orderId());
                        long amount = longArg(args, "amount_cents", requestedAmountCents);
                        requestedAmountCents = amount;
                        String rc = strArg(args, "rule_code", ruleCode);
                        String reason = strArg(args, "reason", context.message());
                        Map<String, Object> callArgs = new LinkedHashMap<>();
                        callArgs.put("ticket_id", context.ticketId());
                        callArgs.put("thread_id", context.threadId());
                        callArgs.put("order_id", orderId);
                        callArgs.put("amount_cents", amount);
                        callArgs.put("rule_code", rc);
                        callArgs.put("reason", reason);
                        context.emit("tool_call", stepNode, null,
                                Map.of("name", "create_approval_task", "args", callArgs));
                        McpToolResult result = gateway.createApprovalTask(
                                context.ticketId(), context.threadId(), orderId, amount, rc, reason);
                        emitToolResult(context, stepNode, "create_approval_task", result);
                        if (result.ok()) {
                            approvalId = String.valueOf(result.data().get("approval_id"));
                            writeResult = result.data();
                            status = "WAITING_APPROVAL";
                            finalAnswer = "该退款申请需要主管审批（规则 " + rc + "）。已创建审批单 " + approvalId
                                    + "，审批通过后将在原会话继续处理退款。";
                            Map<String, Object> interruptMeta = new LinkedHashMap<>();
                            interruptMeta.put("approval_id", approvalId);
                            interruptMeta.put("rule_code", rc);
                            interruptMeta.put("amount_cents", amount);
                            interruptMeta.put("order_id", orderId);
                            context.emit("interrupt", stepNode, "等待主管审批", interruptMeta);
                            emitStepExit(context, stepNode, tool, step.thought());
                            break;
                        }
                        scratchpad.append("OBSERVATION[create_approval_task]: ok=false | rule_code=")
                                .append(nullToEmpty(result.ruleCode()))
                                .append(" | message=").append(nullToEmpty(result.message())).append('\n');
                    }
                    case "submit_refund" -> {
                        if (context.isCancelled()) {
                            status = "CANCELLED";
                            emitStepExit(context, stepNode, tool, step.thought());
                            break;
                        }
                        String orderId = strArg(args, "order_id", context.orderId());
                        long amount = longArg(args, "amount_cents",
                                approvedAmountCents > 0 ? approvedAmountCents : requestedAmountCents);
                        String reason = strArg(args, "reason", context.message());
                        String effectiveApprovalId = strArg(args, "approval_id", approvalId);
                        Map<String, Object> callArgs = new LinkedHashMap<>();
                        callArgs.put("ticket_id", context.ticketId());
                        callArgs.put("order_id", orderId);
                        callArgs.put("amount_cents", amount);
                        callArgs.put("reason", reason);
                        if (!effectiveApprovalId.isBlank()) {
                            callArgs.put("approval_id", effectiveApprovalId);
                        }
                        context.emit("tool_call", stepNode, null, Map.of("name", "submit_refund", "args", callArgs));
                        McpToolResult result = gateway.submitRefund(context.ticketId(), orderId, amount, reason,
                                effectiveApprovalId.isBlank() ? null : effectiveApprovalId);
                        emitToolResult(context, stepNode, "submit_refund", result);
                        if (result.ok()) {
                            writeResult = result.data();
                            approvedAmountCents = amount;
                            decision = nullToEmpty(result.decision());
                            ruleCode = nullToEmpty(result.ruleCode());
                            status = "COMPLETED";
                            scratchpad.append("OBSERVATION[submit_refund]: ok=true | refund_id=")
                                    .append(result.data().getOrDefault("refund_id", ""))
                                    .append(" | txn_id=").append(result.data().getOrDefault("txn_id", ""))
                                    .append(" | order_status=")
                                    .append(result.data().getOrDefault("order_status", "REFUND_PENDING"))
                                    .append('\n');
                        } else {
                            decision = nullToEmpty(result.decision());
                            ruleCode = nullToEmpty(result.ruleCode());
                            Map<String, Object> guardMeta = new LinkedHashMap<>();
                            guardMeta.put("decision", decision);
                            guardMeta.put("rule_code", ruleCode);
                            guardMeta.put("reason", nullToEmpty(result.message()));
                            guardMeta.put("write_allowed", false);
                            context.emit("guard", stepNode, null, guardMeta);
                            scratchpad.append("OBSERVATION[submit_refund]: ok=false | decision=").append(decision)
                                    .append(" | rule_code=").append(ruleCode)
                                    .append(" | message=").append(nullToEmpty(result.message())).append('\n');
                        }
                    }
                    case "get_refund_status" -> {
                        String orderId = strArg(args, "order_id", context.orderId());
                        context.emit("tool_call", stepNode, null,
                                Map.of("name", "get_refund_status", "args", Map.of("order_id", nullToEmpty(orderId))));
                        McpToolResult result = gateway.getRefundStatus(orderId);
                        emitToolResult(context, stepNode, "get_refund_status", result);
                        scratchpad.append("OBSERVATION[get_refund_status]: ok=").append(result.ok())
                                .append(" | status=").append(firstNonBlank(result.data(), "status", "order_status"))
                                .append(" | message=").append(nullToEmpty(result.message())).append('\n');
                    }
                    case "update_shipping_address" -> {
                        if (context.isCancelled()) {
                            status = "CANCELLED";
                            emitStepExit(context, stepNode, tool, step.thought());
                            break;
                        }
                        String orderId = strArg(args, "order_id", context.orderId());
                        String newAddress = strArg(args, "new_address", "");
                        Map<String, Object> callArgs = new LinkedHashMap<>();
                        callArgs.put("ticket_id", context.ticketId());
                        callArgs.put("order_id", orderId);
                        callArgs.put("new_address", newAddress);
                        context.emit("tool_call", stepNode, null,
                                Map.of("name", "update_shipping_address", "args", callArgs));
                        McpToolResult result = gateway.updateShippingAddress(context.ticketId(), orderId, newAddress);
                        emitToolResult(context, stepNode, "update_shipping_address", result);
                        if (result.ok()) {
                            writeResult = result.data();
                            scratchpad.append("OBSERVATION[update_shipping_address]: ok=true | shipping_address=")
                                    .append(result.data().getOrDefault("shipping_address", newAddress)).append('\n');
                        } else {
                            scratchpad.append("OBSERVATION[update_shipping_address]: ok=false | rule_code=")
                                    .append(nullToEmpty(result.ruleCode()))
                                    .append(" | message=").append(nullToEmpty(result.message())).append('\n');
                        }
                    }
                    default -> {
                        scratchpad.append("OBSERVATION[unknown]: ok=false | message=Unsupported action ")
                                .append(tool).append('\n');
                    }
                }

                if ("WAITING_APPROVAL".equals(status) || "CANCELLED".equals(status)) {
                    break;
                }
                if (context.isCancelled()) {
                    status = "CANCELLED";
                    emitStepExit(context, stepNode, tool, step.thought());
                    break;
                }
                emitStepExit(context, stepNode, tool, step.thought());
            }
        } catch (AgentBudgetExceededException budgetError) {
            log.warn("ReAct circuit breaker tripped for thread {}: {}", context.threadId(), budgetError.getMessage());
            status = "FAILED";
            finalAnswer = "触发安全熔断（" + budgetError.budgetType() + " 预算超限）：" + budgetError.getMessage();
            Map<String, Object> errorMeta = new LinkedHashMap<>();
            errorMeta.put("status", status);
            errorMeta.put("mode", context.mode());
            errorMeta.put("budget_type", budgetError.budgetType());
            errorMeta.put("current", budgetError.current());
            errorMeta.put("limit", budgetError.limit());
            context.emit("error", "react_finalize", finalAnswer, errorMeta);
            context.emit("metrics", "react_finalize", null, context.metricsMap());
            persistCheckpoint(context, shopId, orderDate, decision, ruleCode, requestedAmountCents,
                    approvedAmountCents, approvalId, finalAnswer, status, evaluation, writeResult, citations);
            return Map.of("status", status, "finalAnswer", finalAnswer);
        }

        context.emit("node", "react_finalize", null, Map.of("phase", "enter", "mode", context.mode()));
        if ("RUNNING".equals(status)) {
            status = context.isCancelled() ? "CANCELLED" : "COMPLETED";
        }
        if (context.isCancelled() && !"WAITING_APPROVAL".equals(status)) {
            status = "CANCELLED";
            if (finalAnswer.isBlank() || !finalAnswer.contains("取消")) {
                finalAnswer = "请求已取消，未提交任何退款或审批预占。";
            }
            context.emit("cancelled", "react_finalize", finalAnswer, Map.of("status", status, "mode", context.mode()));
        } else {
            String citationBlock = formatCitations(citations);
            if (!citationBlock.isBlank() && !finalAnswer.contains("政策依据：")) {
                finalAnswer = finalAnswer + "\n\n政策依据：\n" + citationBlock;
            }
            context.markFirstToken();
            context.emit("token", "react_finalize", finalAnswer, Map.of("kind", "answer"));
            context.emit("final", "react_finalize", finalAnswer, Map.of("status", status, "mode", context.mode()));
        }
        context.emit("metrics", "react_finalize", null, context.metricsMap());
        persistCheckpoint(context, shopId, orderDate, decision, ruleCode, requestedAmountCents,
                approvedAmountCents, approvalId, finalAnswer, status, evaluation, writeResult, citations);
        context.emit("node", "react_finalize", null, Map.of("phase", "exit", "mode", context.mode()));
        return Map.of("status", status, "finalAnswer", finalAnswer);
    }

    private StringBuilder initScratchpad(AgentRunContext context) {
        StringBuilder sb = new StringBuilder();
        sb.append("USER_ID: ").append(nullToEmpty(context.userId())).append('\n');
        sb.append("TICKET_ID: ").append(nullToEmpty(context.ticketId())).append('\n');
        if (context.orderId() != null && !context.orderId().isBlank()) {
            sb.append("ORDER_ID: ").append(context.orderId()).append('\n');
        }
        if (context.resume() && context.approvalId() != null && !context.approvalId().isBlank()) {
            sb.append("RESUMED_APPROVAL_ID: ").append(context.approvalId()).append('\n');
        }
        if (context.approvalAmountCents() != null) {
            sb.append("APPROVED_AMOUNT_CENTS: ").append(context.approvalAmountCents()).append('\n');
        }
        return sb;
    }

    private void emitStepExit(AgentRunContext context, String stepNode, String tool, String thought) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("phase", "exit");
        meta.put("mode", context.mode());
        meta.put("action", tool);
        if (thought != null && !thought.isBlank()) {
            meta.put("thought", PiiSanitizer.mask(thought));
        }
        context.emit("node", stepNode, null, meta);
    }

    private void emitToolResult(AgentRunContext context, String stepNode, String toolName, McpToolResult result) {
        Map<String, Object> resultMeta = new LinkedHashMap<>();
        resultMeta.put("name", toolName);
        resultMeta.put("ok", result.ok());
        resultMeta.put("decision", result.decision());
        resultMeta.put("rule_code", result.ruleCode());
        resultMeta.put("operation_id", result.operationId());
        resultMeta.put("replayed", result.replayed());
        context.emit("tool_result", stepNode, result.message(), resultMeta);
    }

    private void persistCheckpoint(AgentRunContext context, String shopId, String orderDate, String decision,
                                   String ruleCode, long requestedAmountCents, long approvedAmountCents,
                                   String approvalId, String finalAnswer, String status,
                                   Map<String, Object> evaluation, Map<String, Object> writeResult,
                                   List<PolicyCitationDto> citations) {
        Map<String, Object> persisted = new LinkedHashMap<>();
        persisted.put("mode", context.mode());
        persisted.put("message", PiiSanitizer.mask(context.message()));
        persisted.put("amountCents", requestedAmountCents);
        persisted.put("shopId", shopId);
        persisted.put("orderDate", orderDate);
        persisted.put("decision", decision);
        persisted.put("ruleCode", ruleCode);
        persisted.put("approvedAmountCents", approvedAmountCents);
        persisted.put("approvalId", approvalId);
        persisted.put("finalAnswer", finalAnswer);
        persisted.put("status", status);
        persisted.put("llmMode", context.llmMode());
        if (evaluation != null) {
            persisted.put("evaluation", evaluation);
        }
        if (writeResult != null) {
            persisted.put("writeResult", writeResult);
        }
        if (citations != null && !citations.isEmpty()) {
            persisted.put("citations", citations);
        }
        checkpoints.save(new ThreadState(context.threadId(), context.ticketId(), context.userId(),
                context.orderId(), shopId, status, approvalId.isBlank() ? null : approvalId,
                persisted, null, null));
    }

    private String formatCitations(List<PolicyCitationDto> citations) {
        if (citations == null || citations.isEmpty()) {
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

    private String strArg(Map<String, Object> args, String key, String fallback) {
        Object value = args.get(key);
        if (value != null && !String.valueOf(value).isBlank()) {
            return String.valueOf(value).trim();
        }
        return fallback == null ? "" : fallback;
    }

    private long longArg(Map<String, Object> args, String key, long fallback) {
        Object value = args.get(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value != null) {
            try {
                return Long.parseLong(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private String firstNonBlank(Map<String, Object> map, String... keys) {
        if (map == null) {
            return "";
        }
        for (String key : keys) {
            Object value = map.get(key);
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value);
            }
        }
        return "";
    }

    private long number(Map<String, Object> map, String... keys) {
        if (map == null) {
            return 0L;
        }
        for (String key : keys) {
            Object value = map.get(key);
            if (value instanceof Number number) {
                return number.longValue();
            }
        }
        return 0L;
    }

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
                // try next key
            }
        }
        return null;
    }

    private int intPart(Object value) {
        return value instanceof Number number ? number.intValue() : Integer.parseInt(String.valueOf(value).trim());
    }

    private String yuan(long cents) {
        return BigDecimal.valueOf(cents).movePointLeft(2).toPlainString();
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
