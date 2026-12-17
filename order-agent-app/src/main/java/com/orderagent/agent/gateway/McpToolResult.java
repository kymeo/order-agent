package com.orderagent.agent.gateway;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Map;

/**
 * JSON shape shared by MCP read tools ({ok, rule_code, message, data}) and write tools
 * ({ok, operation_id, decision, rule_code, message, data, replayed}).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record McpToolResult(
        @JsonProperty("ok") boolean ok,
        @JsonProperty("operation_id") String operationId,
        @JsonProperty("decision") String decision,
        @JsonProperty("rule_code") String ruleCode,
        @JsonProperty("message") String message,
        @JsonProperty("data") Map<String, Object> data,
        @JsonProperty("replayed") boolean replayed) {

    public McpToolResult {
        data = data == null ? Map.of() : data;
    }
}
