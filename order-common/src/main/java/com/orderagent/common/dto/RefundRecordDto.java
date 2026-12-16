package com.orderagent.common.dto;

import com.orderagent.common.state.RefundStatus;

import java.time.Instant;

public record RefundRecordDto(
        String refundId,
        String operationId,
        String ticketId,
        String orderId,
        long amountCents,
        RefundStatus status,
        String ruleCode,
        String reason,
        String approvedBy,
        Instant createdAt,
        Instant updatedAt
) {
}
