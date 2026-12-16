package com.orderagent.common.dto;

public record ApprovalDecisionRequest(
        String decision,
        Long approvedAmountCents,
        String supervisorId,
        String comment
) {
}
