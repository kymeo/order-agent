package com.orderagent.mcp.gateway.db;

import com.orderagent.common.state.OrderStatus;

import java.time.LocalDate;
import java.time.OffsetDateTime;

public record OrderRow(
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
        OffsetDateTime updatedAt) {
}
