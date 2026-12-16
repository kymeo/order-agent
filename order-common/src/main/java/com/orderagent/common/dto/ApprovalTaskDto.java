package com.orderagent.common.dto;

import com.orderagent.common.state.ApprovalStatus;

import java.time.Instant;

public record ApprovalTaskDto(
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
        Instant createdAt,
        Instant decidedAt
) {
}
