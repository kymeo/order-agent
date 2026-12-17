package com.orderagent.agent.gateway;

/**
 * MCP tool seam consumed by the graph. Production implementation calls the Streamable HTTP MCP server
 * (order-mcp-server); tests substitute a deterministic in-memory implementation.
 */
public interface OrderToolGateway {

    McpToolResult getOrder(String orderId);

    McpToolResult getRefundStatus(String orderId);

    McpToolResult evaluateRefundPolicy(String ticketId, String orderId, long amountCents, String reason,
                                       String evaluationDate);

    McpToolResult submitRefund(String ticketId, String orderId, long amountCents, String reason, String approvalId);

    McpToolResult createApprovalTask(String ticketId, String threadId, String orderId, long amountCents,
                                     String ruleCode, String reason);

    McpToolResult cancelRefundReservation(String ticketId, String orderId, String approvalId);

    McpToolResult updateShippingAddress(String ticketId, String orderId, String newAddress);

    McpToolResult createAfterSalesTicket(String ticketId, String orderId, String userId, String type, String summary);
}
