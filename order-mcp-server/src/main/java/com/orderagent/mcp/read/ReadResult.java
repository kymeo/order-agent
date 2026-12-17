package com.orderagent.mcp.read;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Map;

public record ReadResult(
        @JsonProperty("ok") boolean ok,
        @JsonProperty("rule_code") String ruleCode,
        @JsonProperty("message") String message,
        @JsonProperty("data") Object data) {

    public ReadResult {
        if (data == null) {
            data = Map.of();
        }
    }

    public static ReadResult ok(Object data) {
        return new ReadResult(true, "OK", "OK", data);
    }

    public static ReadResult evaluated(String ruleCode, String message, Object data) {
        return new ReadResult(true, ruleCode, message, data);
    }

    public static ReadResult error(String ruleCode, String message) {
        return new ReadResult(false, ruleCode, message, Map.of());
    }
}
