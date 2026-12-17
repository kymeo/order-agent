package com.orderagent.mcp.gateway.db;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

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
}
