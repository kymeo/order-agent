package com.orderagent.mcp.gateway.db;

import com.orderagent.common.state.OrderStatus;
import com.orderagent.common.state.RefundStatus;

public record RefundRow(
        String refundId,
        String operationId,
        String ticketId,
        String orderId,
        long amountCents,
        RefundStatus status,
        OrderStatus prevOrderStatus,
        String ruleCode,
        String reason,
        String approvalId,
        String approvedBy) {
}
