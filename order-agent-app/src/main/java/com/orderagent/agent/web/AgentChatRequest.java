package com.orderagent.agent.web;

public record AgentChatRequest(
        String threadId,
        String ticketId,
        String userId,
        String orderId,
        String message,
        String mode) {
}
