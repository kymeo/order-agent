package com.orderagent.agent.gateway;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Extracts the domain McpToolResult from the payload returned by Spring AI MCP tool callbacks.
 * SyncMcpToolCallback serializes the MCP CallToolResult content list (JSON array of text items)
 * rather than the tool's raw JSON object, while direct callers may supply the object itself.
 */
public final class McpToolResultParser {

    private McpToolResultParser() {
    }

    public static McpToolResult parse(ObjectMapper objectMapper, String response) throws JsonProcessingException {
        if (response == null || response.isBlank()) {
            throw new IllegalArgumentException("Empty MCP tool response");
        }
        JsonNode root = objectMapper.readTree(response);
        JsonNode payload = unwrap(objectMapper, root);
        if (payload == null || !payload.isObject()) {
            throw new IllegalArgumentException("MCP tool response did not contain a JSON object payload");
        }
        return objectMapper.treeToValue(payload, McpToolResult.class);
    }

    private static JsonNode unwrap(ObjectMapper mapper, JsonNode node) throws JsonProcessingException {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return unwrap(mapper, mapper.readTree(node.asText()));
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                JsonNode extracted = fromContentItem(mapper, item);
                if (extracted != null) {
                    return extracted;
                }
            }
            return null;
        }
        if (node.isObject()) {
            JsonNode ok = node.get("ok");
            if (ok != null && ok.isBoolean()) {
                return node;
            }
            JsonNode content = node.get("content");
            if (content != null && content.isArray()) {
                return unwrap(mapper, content);
            }
            JsonNode structured = node.get("structuredContent");
            if (structured != null && !structured.isNull()) {
                return unwrap(mapper, structured);
            }
            JsonNode text = node.get("text");
            if (text != null && text.isTextual()) {
                return fromText(mapper, text.asText());
            }
            return node;
        }
        return null;
    }

    private static JsonNode fromContentItem(ObjectMapper mapper, JsonNode item) {
        if (item == null || item.isNull()) {
            return null;
        }
        if (item.isTextual()) {
            return fromText(mapper, item.asText());
        }
        if (item.isObject()) {
            JsonNode ok = item.get("ok");
            if (ok != null && ok.isBoolean()) {
                return item;
            }
            JsonNode text = item.get("text");
            if (text != null && text.isTextual()) {
                return fromText(mapper, text.asText());
            }
        }
        return null;
    }

    private static JsonNode fromText(ObjectMapper mapper, String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return unwrap(mapper, mapper.readTree(text));
        } catch (JsonProcessingException error) {
            return null;
        }
    }
}
