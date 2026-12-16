package com.orderagent.common.policy;

import com.orderagent.common.state.OrderStatus;

import java.time.LocalDate;

public record RefundProposal(
        String ticketId,
        String orderId,
        String shopId,
        String userId,
        long requestedAmountCents,
        String reason,
        String category,
        LocalDate orderDate,
        LocalDate deliveredDate,
        LocalDate evaluationDate,
        long paidAmountCents,
        long alreadyRefundedCents,
        OrderStatus orderStatus,
        boolean vipMember,
        boolean highRiskFlag,
        boolean openedPackage,
        boolean supervisorApproved,
        String supervisorId
) {
}
