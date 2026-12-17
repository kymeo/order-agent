package com.orderagent.mcp.gateway;

public record ApprovalTaskRequest(
        String ticketId,
        String threadId,
        String orderId,
        long amountCents,
        String ruleCode,
        String reason) {
}
