package com.orderagent.agent.approval;

import com.orderagent.common.dto.ApprovalTaskDto;

public class ApprovalConflictException extends RuntimeException {

    private final ApprovalTaskDto existing;

    public ApprovalConflictException(ApprovalTaskDto existing) {
        super("Approval already decided: " + existing.approvalId());
        this.existing = existing;
    }

    public ApprovalTaskDto existing() {
        return existing;
    }
}
