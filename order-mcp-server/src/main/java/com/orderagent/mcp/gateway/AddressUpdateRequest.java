package com.orderagent.mcp.gateway;

public record AddressUpdateRequest(String ticketId, String orderId, String newAddress) {
}
