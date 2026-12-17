package com.orderagent.mcp.gateway.db;

import com.orderagent.common.state.OrderStatus;
import com.orderagent.common.state.RefundStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

@Repository
public class RefundRepository {

    private static final String COLUMNS = "refund_id, operation_id, ticket_id, order_id, amount_cents, status, "
            + "prev_order_status, rule_code, reason, approval_id, approved_by";

    private final JdbcTemplate jdbc;

    public RefundRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertProcessing(String refundId, String operationId, String ticketId, String orderId,
                                 long amountCents, String prevOrderStatus, String ruleCode, String reason,
                                 String approvalId, String approvedBy) {
        jdbc.update(
                "INSERT INTO refund_records(refund_id, operation_id, ticket_id, order_id, amount_cents, status, "
                        + "prev_order_status, rule_code, reason, approval_id, approved_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, 'PROCESSING', ?, ?, ?, ?, ?, now(), now())",
                refundId, operationId, ticketId, orderId, amountCents, prevOrderStatus, ruleCode, reason,
                approvalId, approvedBy);
    }

    public void insertPendingApproval(String refundId, String operationId, String ticketId, String orderId,
                                      long amountCents, String prevOrderStatus, String ruleCode, String reason,
                                      String approvalId) {
        jdbc.update(
                "INSERT INTO refund_records(refund_id, operation_id, ticket_id, order_id, amount_cents, status, "
                        + "prev_order_status, rule_code, reason, approval_id, approved_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, 'PENDING_APPROVAL', ?, ?, ?, ?, NULL, now(), now())",
                refundId, operationId, ticketId, orderId, amountCents, prevOrderStatus, ruleCode, reason, approvalId);
    }

    public Optional<RefundRow> findByApprovalIdForUpdate(String approvalId) {
        List<RefundRow> rows = jdbc.query(
                "SELECT " + COLUMNS + " FROM refund_records WHERE approval_id = ? "
                        + "ORDER BY created_at DESC LIMIT 1 FOR UPDATE",
                this::map, approvalId);
        return rows.stream().findFirst();
    }

    public Optional<RefundRow> findByIdForUpdate(String refundId) {
        List<RefundRow> rows = jdbc.query(
                "SELECT " + COLUMNS + " FROM refund_records WHERE refund_id = ? FOR UPDATE", this::map, refundId);
        return rows.stream().findFirst();
    }

    public int markSucceeded(String refundId) {
        return jdbc.update(
                "UPDATE refund_records SET status = 'SUCCEEDED', updated_at = now() "
                        + "WHERE refund_id = ? AND status = 'PROCESSING'",
                refundId);
    }

    public int promoteToProcessing(String refundId, long amountCents, String ruleCode, String reason, String approvedBy) {
        return jdbc.update(
                "UPDATE refund_records SET amount_cents = ?, status = 'PROCESSING', rule_code = ?, reason = ?, "
                        + "approved_by = ?, updated_at = now() WHERE refund_id = ? AND status = 'PENDING_APPROVAL'",
                amountCents, ruleCode, reason, approvedBy, refundId);
    }

    public int cancel(String refundId) {
        return jdbc.update(
                "UPDATE refund_records SET status = 'CANCELLED', updated_at = now() "
                        + "WHERE refund_id = ? AND status = 'PENDING_APPROVAL'",
                refundId);
    }

    private RefundRow map(ResultSet rs, int rowNum) throws SQLException {
        return new RefundRow(
                rs.getString("refund_id"),
                rs.getString("operation_id"),
                rs.getString("ticket_id"),
                rs.getString("order_id"),
                rs.getLong("amount_cents"),
                RefundStatus.valueOf(rs.getString("status")),
                OrderStatus.valueOf(rs.getString("prev_order_status")),
                rs.getString("rule_code"),
                rs.getString("reason"),
                rs.getString("approval_id"),
                rs.getString("approved_by"));
    }
}
