package com.orderagent.mcp.gateway.db;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class LedgerRepository {

    private final JdbcTemplate jdbc;

    public LedgerRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Claims the operation id exactly once. Returns true when this caller inserted the IN_PROGRESS row,
     * false when the operation id already exists (replay or concurrent duplicate).
     */
    public boolean claim(String operationId, String ticketId, String orderId, String action, String requestJson) {
        int inserted = jdbc.update(
                "INSERT INTO tool_execution_ledger(operation_id, ticket_id, order_id, action, status, request_json, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, 'IN_PROGRESS', ?::jsonb, now(), now()) "
                        + "ON CONFLICT (operation_id) DO NOTHING",
                operationId, ticketId, orderId, action, requestJson);
        return inserted == 1;
    }

    public Optional<LedgerRecord> find(String operationId) {
        List<LedgerRecord> rows = jdbc.query(
                "SELECT operation_id, status, response_json::text AS response_json "
                        + "FROM tool_execution_ledger WHERE operation_id = ?",
                (rs, rowNum) -> new LedgerRecord(
                        rs.getString("operation_id"),
                        rs.getString("status"),
                        rs.getString("response_json")),
                operationId);
        return rows.stream().findFirst();
    }

    public void finalizeOperation(String operationId, String status, String responseJson) {
        int updated = jdbc.update(
                "UPDATE tool_execution_ledger SET status = ?, response_json = ?::jsonb, updated_at = now() "
                        + "WHERE operation_id = ? AND status = 'IN_PROGRESS'",
                status, responseJson, operationId);
        if (updated != 1) {
            throw new IllegalStateException("Ledger finalize refused for operation " + operationId);
        }
    }

    public void markFailed(String operationId, String responseJson) {
        jdbc.update(
                "UPDATE tool_execution_ledger SET status = 'FAILED', response_json = ?::jsonb, updated_at = now() "
                        + "WHERE operation_id = ? AND status = 'IN_PROGRESS'",
                responseJson, operationId);
    }
}
