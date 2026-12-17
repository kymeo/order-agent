package com.orderagent.mcp.gateway.db;

import com.orderagent.common.state.ApprovalStatus;

import java.time.OffsetDateTime;

public record ApprovalRow(
        String approvalId,
        String threadId,
        String ticketId,
        String orderId,
        String shopId,
        long requestedAmountCents,
        Long approvedAmountCents,
        String ruleCode,
        String reason,
        ApprovalStatus status,
        String supervisorId,
        String supervisorComment,
        OffsetDateTime createdAt,
        OffsetDateTime decidedAt) {
}
