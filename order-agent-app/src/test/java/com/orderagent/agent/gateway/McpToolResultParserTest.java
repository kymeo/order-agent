package com.orderagent.agent.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpToolResultParserTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private final String writePayload = "{\"ok\":true,\"operation_id\":\"op-1\",\"decision\":\"AUTO_APPROVE_FAST\","
            + "\"rule_code\":\"AUTO_FAST_UNDER_50_YUAN\",\"message\":\"Refund submitted\","
            + "\"data\":{\"refund_id\":\"RF-1\",\"amount_cents\":5000},\"replayed\":false}";

    @Test
    void parsesDirectMcpToolResultObject() throws Exception {
        McpToolResult result = McpToolResultParser.parse(objectMapper, writePayload);

        assertThat(result.ok()).isTrue();
        assertThat(result.operationId()).isEqualTo("op-1");
        assertThat(result.decision()).isEqualTo("AUTO_APPROVE_FAST");
        assertThat(result.ruleCode()).isEqualTo("AUTO_FAST_UNDER_50_YUAN");
        assertThat(((Number) result.data().get("amount_cents")).longValue()).isEqualTo(5000L);
    }

    @Test
    void parsesMcpTextContentArray() throws Exception {
        String callbackPayload = objectMapper.writeValueAsString(
                List.of(Map.of("type", "text", "text", writePayload)));

        McpToolResult result = McpToolResultParser.parse(objectMapper, callbackPayload);

        assertThat(result.ok()).isTrue();
        assertThat(result.operationId()).isEqualTo("op-1");
        assertThat(result.data().get("refund_id")).isEqualTo("RF-1");
    }

    @Test
    void parsesCallToolResultWrapperWithContentArray() throws Exception {
        String wrapped = "{\"content\":[{\"type\":\"text\",\"text\":"
                + objectMapper.writeValueAsString(writePayload) + "}],\"isError\":false}";

        McpToolResult result = McpToolResultParser.parse(objectMapper, wrapped);

        assertThat(result.ok()).isTrue();
        assertThat(result.decision()).isEqualTo("AUTO_APPROVE_FAST");
    }

    @Test
    void parsesQuotedJsonStringPayload() throws Exception {
        McpToolResult result = McpToolResultParser.parse(objectMapper,
                objectMapper.writeValueAsString(writePayload));

        assertThat(result.ruleCode()).isEqualTo("AUTO_FAST_UNDER_50_YUAN");
    }

    @Test
    void parsesReadResultShapeWithoutWriteFields() throws Exception {
        String readPayload = "{\"ok\":false,\"rule_code\":\"ERR_ORDER_NOT_FOUND\","
                + "\"message\":\"Order not found: ORD-X\",\"data\":{}}";
        String callbackPayload = objectMapper.writeValueAsString(
                List.of(Map.of("type", "text", "text", readPayload)));

        McpToolResult result = McpToolResultParser.parse(objectMapper, callbackPayload);

        assertThat(result.ok()).isFalse();
        assertThat(result.ruleCode()).isEqualTo("ERR_ORDER_NOT_FOUND");
        assertThat(result.operationId()).isNull();
        assertThat(result.data()).isEmpty();
    }

    @Test
    void rejectsUnparseableOrEmptyPayloads() {
        assertThatThrownBy(() -> McpToolResultParser.parse(objectMapper, "[]"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> McpToolResultParser.parse(objectMapper,
                "[{\"type\":\"text\",\"text\":\"plain error\"}]"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> McpToolResultParser.parse(objectMapper, " "))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
