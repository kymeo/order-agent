package com.orderagent.mcp.gateway;

public record RefundRequest(
        String ticketId,
        String orderId,
        long amountCents,
        String reason,
        String approvalId) {
}
