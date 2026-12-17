package com.orderagent.mcp.gateway;

public record CreateTicketRequest(String ticketId, String orderId, String userId, String type, String summary) {
}
