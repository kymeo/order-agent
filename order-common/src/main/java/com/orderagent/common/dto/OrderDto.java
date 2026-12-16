package com.orderagent.common.dto;

import com.orderagent.common.state.OrderStatus;

import java.time.Instant;
import java.time.LocalDate;

public record OrderDto(
        String orderId,
        String shopId,
        String userId,
        String itemName,
        String category,
        long paidAmountCents,
        long refundedAmountCents,
        OrderStatus status,
        LocalDate orderDate,
        LocalDate deliveredDate,
        boolean vipMember,
        boolean highRiskFlag,
        boolean openedPackage,
        String shippingAddress,
        String trackingNo,
        String logisticsStatus,
        long version,
        Instant updatedAt
) {
}
