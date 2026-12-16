package com.orderagent.common.dto;

import java.time.Instant;

public record LedgerEntryDto(
        String operationId,
        String ticketId,
        String orderId,
        String action,
        String status,
        String responseJson,
        Instant createdAt
) {
}
