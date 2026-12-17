package com.orderagent.mcp.gateway.db;

import com.orderagent.common.state.ApprovalStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class ApprovalRepository {

    private static final String COLUMNS = "approval_id, thread_id, ticket_id, order_id, shop_id, requested_amount_cents, "
            + "approved_amount_cents, rule_code, reason, status, supervisor_id, supervisor_comment, created_at, decided_at";

    private final JdbcTemplate jdbc;

    public ApprovalRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<ApprovalRow> findByIdForUpdate(String approvalId) {
        List<ApprovalRow> rows = jdbc.query(
                "SELECT " + COLUMNS + " FROM approval_tasks WHERE approval_id = ? FOR UPDATE", this::map, approvalId);
        return rows.stream().findFirst();
    }

    public void insertPending(String approvalId, String threadId, String ticketId, String orderId, String shopId,
                              long requestedAmountCents, String ruleCode, String reason) {
        jdbc.update(
                "INSERT INTO approval_tasks(approval_id, thread_id, ticket_id, order_id, shop_id, "
                        + "requested_amount_cents, approved_amount_cents, rule_code, reason, status, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, NULL, ?, ?, 'PENDING', now())",
                approvalId, threadId, ticketId, orderId, shopId, requestedAmountCents, ruleCode, reason);
    }

    public int cancelIfOpen(String approvalId) {
        return jdbc.update(
                "UPDATE approval_tasks SET status = 'CANCELLED', decided_at = COALESCE(decided_at, now()) "
                        + "WHERE approval_id = ? AND status IN ('PENDING','APPROVED','MODIFIED_AND_APPROVED')",
                approvalId);
    }

    private ApprovalRow map(ResultSet rs, int rowNum) throws SQLException {
        long approved = rs.getLong("approved_amount_cents");
        Long approvedAmountCents = rs.wasNull() ? null : approved;
        return new ApprovalRow(
                rs.getString("approval_id"),
                rs.getString("thread_id"),
                rs.getString("ticket_id"),
                rs.getString("order_id"),
                rs.getString("shop_id"),
                rs.getLong("requested_amount_cents"),
                approvedAmountCents,
                rs.getString("rule_code"),
                rs.getString("reason"),
                ApprovalStatus.valueOf(rs.getString("status")),
                rs.getString("supervisor_id"),
                rs.getString("supervisor_comment"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("decided_at", OffsetDateTime.class));
    }
}
