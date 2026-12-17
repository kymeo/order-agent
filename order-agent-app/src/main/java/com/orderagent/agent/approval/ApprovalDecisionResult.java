package com.orderagent.agent.approval;

import com.orderagent.common.dto.ApprovalTaskDto;

public record ApprovalDecisionResult(
        ApprovalTaskDto approval,
        String threadId,
        String threadStatus,
        String finalAnswer) {
}
