package com.orderagent.agent.gateway;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Calls order-mcp-server tools through Spring AI MCP client tool callbacks (streamable HTTP /mcp).
 */
@Component
public class McpOrderToolGateway implements OrderToolGateway {

    private final ObjectProvider<ToolCallbackProvider> providers;
    private final ObjectMapper objectMapper;
    private volatile Map<String, ToolCallback> callbacks;

    public McpOrderToolGateway(ObjectProvider<ToolCallbackProvider> providers, ObjectMapper objectMapper) {
        this.providers = providers;
        this.objectMapper = objectMapper;
    }

    @Override
    public McpToolResult getOrder(String orderId) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("order_id", orderId);
        return call("get_order", args);
    }

    @Override
    public McpToolResult getRefundStatus(String orderId) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("order_id", orderId);
        return call("get_refund_status", args);
    }

    @Override
    public McpToolResult evaluateRefundPolicy(String ticketId, String orderId, long amountCents, String reason,
                                              String evaluationDate) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ticket_id", ticketId);
        args.put("order_id", orderId);
        args.put("amount_cents", amountCents);
        args.put("reason", reason);
        if (evaluationDate != null && !evaluationDate.isBlank()) {
            args.put("evaluation_date", evaluationDate);
        }
        return call("evaluate_refund_policy", args);
    }

    @Override
    public McpToolResult submitRefund(String ticketId, String orderId, long amountCents, String reason,
                                      String approvalId) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ticket_id", ticketId);
        args.put("order_id", orderId);
        args.put("amount_cents", amountCents);
        args.put("reason", reason);
        if (approvalId != null && !approvalId.isBlank()) {
            args.put("approval_id", approvalId);
        }
        return call("submit_refund", args);
    }

    @Override
    public McpToolResult createApprovalTask(String ticketId, String threadId, String orderId, long amountCents,
                                            String ruleCode, String reason) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ticket_id", ticketId);
        args.put("thread_id", threadId);
        args.put("order_id", orderId);
        args.put("amount_cents", amountCents);
        args.put("rule_code", ruleCode);
        args.put("reason", reason);
        return call("create_approval_task", args);
    }

    @Override
    public McpToolResult cancelRefundReservation(String ticketId, String orderId, String approvalId) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ticket_id", ticketId);
        args.put("order_id", orderId);
        args.put("approval_id", approvalId);
        return call("cancel_refund_reservation", args);
    }

    @Override
    public McpToolResult updateShippingAddress(String ticketId, String orderId, String newAddress) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ticket_id", ticketId);
        args.put("order_id", orderId);
        args.put("new_address", newAddress);
        return call("update_shipping_address", args);
    }

    @Override
    public McpToolResult createAfterSalesTicket(String ticketId, String orderId, String userId, String type,
                                                String summary) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ticket_id", ticketId);
        args.put("order_id", orderId);
        args.put("user_id", userId);
        args.put("type", type);
        args.put("summary", summary);
        return call("create_after_sales_ticket", args);
    }

    private McpToolResult call(String toolName, Map<String, Object> args) {
        ToolCallback callback = callback(toolName);
        try {
            String response = callback.call(objectMapper.writeValueAsString(args));
            return McpToolResultParser.parse(objectMapper, response);
        } catch (JsonProcessingException | IllegalArgumentException error) {
            throw new IllegalStateException("Failed to (de)serialize MCP tool call " + toolName, error);
        }
    }

    private ToolCallback callback(String toolName) {
        Map<String, ToolCallback> current = callbacks;
        if (current == null) {
            synchronized (this) {
                current = callbacks;
                if (current == null) {
                    Map<String, ToolCallback> loaded = new LinkedHashMap<>();
                    providers.orderedStream().forEach(provider ->
                            Arrays.stream(provider.getToolCallbacks())
                                    .forEach(callback -> loaded.put(callback.getToolDefinition().name(), callback)));
                    current = loaded;
                    callbacks = loaded;
                }
            }
        }
        ToolCallback callback = current.get(toolName);
        if (callback == null) {
            throw new IllegalStateException("MCP tool unavailable: " + toolName
                    + " (order-mcp-server not connected at /mcp)");
        }
        return callback;
    }
}
