package com.orderagent.mcp.gateway;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Map;

/**
 * Unified tool response JSON: {ok, operation_id, decision, rule_code, message, data, replayed}.
 */
public record ToolResponse(
        @JsonProperty("ok") boolean ok,
        @JsonProperty("operation_id") String operationId,
        @JsonProperty("decision") String decision,
        @JsonProperty("rule_code") String ruleCode,
        @JsonProperty("message") String message,
        @JsonProperty("data") Map<String, Object> data,
        @JsonProperty("replayed") boolean replayed) {

    public ToolResponse {
        data = data == null ? Map.of() : data;
    }

    public ToolResponse asReplayed() {
        return new ToolResponse(ok, operationId, decision, ruleCode, message, data, true);
    }
}
