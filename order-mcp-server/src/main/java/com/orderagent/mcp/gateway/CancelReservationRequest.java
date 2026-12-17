package com.orderagent.mcp.gateway;

public record CancelReservationRequest(String ticketId, String orderId, String approvalId) {
}
