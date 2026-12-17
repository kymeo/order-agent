package com.orderagent.mcp.gateway.db;

public record PaymentTxnRow(
        String txnId,
        String refundId,
        String operationId,
        long amountCents,
        String status,
        int attempts) {
}
