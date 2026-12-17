package com.orderagent.mcp.callback;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RefundCallbackDlqRepository {

    private final JdbcTemplate jdbc;

    public RefundCallbackDlqRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(String operationId, String payloadJson, String lastError, int attempts) {
        jdbc.update(
                "INSERT INTO refund_callback_dlq(operation_id, payload_json, last_error, attempts, created_at) "
                        + "VALUES (?, ?::jsonb, ?, ?, now())",
                operationId == null || operationId.isBlank() ? "UNKNOWN" : operationId,
                payloadJson, lastError, attempts);
    }
}
