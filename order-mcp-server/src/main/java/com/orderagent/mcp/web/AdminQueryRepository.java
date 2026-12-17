package com.orderagent.mcp.web;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/**
 * Bounded, explicit-column admin list queries (never SELECT * and always LIMIT-bounded).
 */
@Repository
public class AdminQueryRepository {

    private final JdbcTemplate jdbc;

    public AdminQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> orders(int limit) {
        return jdbc.queryForList(
                "SELECT order_id, shop_id, user_id, item_name, category, paid_amount_cents, refunded_amount_cents, "
                        + "status, order_date, delivered_date, vip_member, high_risk_flag, opened_package, "
                        + "shipping_address, tracking_no, logistics_status, version, updated_at "
                        + "FROM orders ORDER BY order_id LIMIT ?", limit);
    }

    public List<Map<String, Object>> refunds(int limit) {
        return jdbc.queryForList(
                "SELECT refund_id, operation_id, ticket_id, order_id, amount_cents, status, prev_order_status, "
                        + "rule_code, reason, approval_id, approved_by, created_at, updated_at "
                        + "FROM refund_records ORDER BY created_at DESC, refund_id LIMIT ?", limit);
    }

    public List<Map<String, Object>> ledger(int limit) {
        return jdbc.queryForList(
                "SELECT operation_id, ticket_id, order_id, action, status, request_json::text AS request_json, "
                        + "response_json::text AS response_json, created_at, updated_at "
                        + "FROM tool_execution_ledger ORDER BY created_at DESC, operation_id LIMIT ?", limit);
    }

    public List<Map<String, Object>> transactions(int limit) {
        return jdbc.queryForList(
                "SELECT txn_id, refund_id, operation_id, amount_cents, status, attempts, created_at, updated_at "
                        + "FROM payment_transactions ORDER BY created_at DESC, txn_id LIMIT ?", limit);
    }

    public List<Map<String, Object>> wallets(int limit) {
        return jdbc.queryForList(
                "SELECT user_id, balance_cents, updated_at FROM buyer_wallets ORDER BY user_id LIMIT ?", limit);
    }

    public List<Map<String, Object>> approvals(int limit) {
        return jdbc.queryForList(
                "SELECT approval_id, thread_id, ticket_id, order_id, shop_id, requested_amount_cents, "
                        + "approved_amount_cents, rule_code, reason, status, supervisor_id, supervisor_comment, "
                        + "created_at, decided_at FROM approval_tasks ORDER BY created_at DESC, approval_id LIMIT ?",
                limit);
    }

    public List<Map<String, Object>> dlq(int limit) {
        return jdbc.queryForList(
                "SELECT id, operation_id, payload_json::text AS payload_json, last_error, attempts, created_at "
                        + "FROM refund_callback_dlq ORDER BY id DESC LIMIT ?", limit);
    }
}
