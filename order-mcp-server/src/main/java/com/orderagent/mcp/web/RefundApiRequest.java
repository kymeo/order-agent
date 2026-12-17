package com.orderagent.mcp.web;

import com.fasterxml.jackson.annotation.JsonProperty;

public record RefundApiRequest(
        @JsonProperty("ticket_id") String ticketId,
        @JsonProperty("order_id") String orderId,
        @JsonProperty("amount_cents") Long amountCents,
        @JsonProperty("reason") String reason,
        @JsonProperty("approval_id") String approvalId) {
}
