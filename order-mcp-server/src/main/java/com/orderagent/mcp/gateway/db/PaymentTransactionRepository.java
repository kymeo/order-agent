package com.orderagent.mcp.gateway.db;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class PaymentTransactionRepository {

    private final JdbcTemplate jdbc;

    public PaymentTransactionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertPending(String txnId, String refundId, String operationId, long amountCents) {
        jdbc.update(
                "INSERT INTO payment_transactions(txn_id, refund_id, operation_id, amount_cents, status, attempts, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, 'PENDING', 0, now(), now())",
                txnId, refundId, operationId, amountCents);
    }

    public Optional<PaymentTxnRow> findByTxnIdForUpdate(String txnId) {
        List<PaymentTxnRow> rows = jdbc.query(
                "SELECT txn_id, refund_id, operation_id, amount_cents, status, attempts "
                        + "FROM payment_transactions WHERE txn_id = ? FOR UPDATE",
                (rs, rowNum) -> new PaymentTxnRow(
                        rs.getString("txn_id"),
                        rs.getString("refund_id"),
                        rs.getString("operation_id"),
                        rs.getLong("amount_cents"),
                        rs.getString("status"),
                        rs.getInt("attempts")),
                txnId);
        return rows.stream().findFirst();
    }

    public int markSucceeded(String txnId) {
        return jdbc.update(
                "UPDATE payment_transactions SET status = 'SUCCEEDED', attempts = attempts + 1, updated_at = now() "
                        + "WHERE txn_id = ? AND status = 'PENDING'",
                txnId);
    }
}
