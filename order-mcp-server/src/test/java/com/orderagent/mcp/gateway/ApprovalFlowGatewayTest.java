package com.orderagent.mcp.gateway;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:5432/order_agent_test",
        "spring.flyway.clean-disabled=false",
        "order-mcp.callback.scheduler-enabled=false"
})
class ApprovalFlowGatewayTest {

    @Autowired
    private WriteGateway gateway;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RedissonClient redissonClient;

    @Autowired
    private Flyway flyway;

    @BeforeEach
    void resetDatabase() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).contains("test");
        flyway.clean();
        flyway.migrate();
    }

    @Test
    void createApprovalTaskAtomicallyReservesOrderRefundAndLedger() {
        ToolResponse res = createApproval("TK-A-004", "thread-004", "ORD-A-004", 20001L,
                "HITL_AMOUNT_EXCEEDS_200_YUAN", "整单退");

        assertThat(res.ok()).isTrue();
        assertThat(res.replayed()).isFalse();
        assertThat(res.decision()).isEqualTo("REQUIRE_HITL");
        assertThat(res.ruleCode()).isEqualTo("HITL_AMOUNT_EXCEEDS_200_YUAN");
        String approvalId = (String) res.data().get("approval_id");
        String refundId = (String) res.data().get("refund_id");
        assertThat(approvalId).startsWith("AP-");
        assertThat(refundId).startsWith("RF-");

        Map<String, Object> approval = jdbc.queryForMap("SELECT * FROM approval_tasks WHERE approval_id = ?", approvalId);
        assertThat(approval.get("status")).isEqualTo("PENDING");
        assertThat(approval.get("thread_id")).isEqualTo("thread-004");
        assertThat(approval.get("ticket_id")).isEqualTo("TK-A-004");
        assertThat(approval.get("order_id")).isEqualTo("ORD-A-004");
        assertThat(approval.get("shop_id")).isEqualTo("SHOP_A");
        assertThat(((Number) approval.get("requested_amount_cents")).longValue()).isEqualTo(20001L);
        assertThat(approval.get("approved_amount_cents")).isNull();
        assertThat(approval.get("supervisor_id")).isNull();

        Map<String, Object> refund = jdbc.queryForMap("SELECT * FROM refund_records WHERE refund_id = ?", refundId);
        assertThat(refund.get("status")).isEqualTo("PENDING_APPROVAL");
        assertThat(refund.get("prev_order_status")).isEqualTo("DELIVERED");
        assertThat(refund.get("approval_id")).isEqualTo(approvalId);
        assertThat(((Number) refund.get("amount_cents")).longValue()).isEqualTo(20001L);

        assertThat(orderColumn("ORD-A-004", "status")).isEqualTo("REFUND_PENDING");
        assertThat(orderLong("ORD-A-004", "version")).isEqualTo(1L);
        assertThat(count("SELECT count(*) FROM payment_transactions")).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM tool_execution_ledger WHERE operation_id = ?", String.class, res.operationId()))
                .isEqualTo("SUCCEEDED");
        assertThat(redissonClient.getLock("lock:order:ORD-A-004").isLocked()).isFalse();

        ToolResponse replay = createApproval("TK-A-004", "thread-004", "ORD-A-004", 20001L,
                "HITL_AMOUNT_EXCEEDS_200_YUAN", "整单退");
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.data()).isEqualTo(res.data());
        assertThat(count("SELECT count(*) FROM approval_tasks")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM refund_records")).isEqualTo(1);
        assertThat(orderLong("ORD-A-004", "version")).isEqualTo(1L);
    }

    @Test
    void createApprovalTaskRejectsDeniedAutoEligibleTerminalAndAlreadyReservedOrders() {
        ToolResponse fast = createApproval("TK-A-001", "th-1", "ORD-A-001", 5000L, "X", "不需要审批");
        assertThat(fast.ok()).isFalse();
        assertThat(fast.ruleCode()).isEqualTo("ERR_APPROVAL_NOT_REQUIRED");

        ToolResponse blacklist = createApproval("TK-A-009", "th-2", "ORD-A-009", 3000L, "X", "定制款");
        assertThat(blacklist.ok()).isFalse();
        assertThat(blacklist.decision()).isEqualTo("DENY");
        assertThat(blacklist.ruleCode()).isEqualTo("ERR_NON_RETURNABLE_CATEGORY");

        ToolResponse beyondMax = createApproval("TK-A-006", "th-3", "ORD-A-006", 3000L, "X", "超硬上限");
        assertThat(beyondMax.ok()).isFalse();
        assertThat(beyondMax.ruleCode()).isEqualTo("ERR_EXCEEDS_MAX_WINDOW");

        ToolResponse terminal = createApproval("TK-A-016", "th-4", "ORD-A-016", 1000L, "X", "终态");
        assertThat(terminal.ok()).isFalse();
        assertThat(terminal.ruleCode()).isEqualTo("ERR_INVALID_ORDER_STATE");

        ToolResponse zero = createApproval("TK-A-004", "th-5", "ORD-A-004", 0L, "X", "零金额");
        assertThat(zero.ok()).isFalse();
        assertThat(zero.ruleCode()).isEqualTo("ERR_INVALID_AMOUNT");

        ToolResponse missing = createApproval("TK-GHOST", "th-6", "ORD-NOPE", 30000L, "X", "不存在");
        assertThat(missing.ok()).isFalse();
        assertThat(missing.ruleCode()).isEqualTo("ERR_ORDER_NOT_FOUND");

        // PAID order above 200 yuan can be reserved, but only once.
        ToolResponse paidReserve = createApproval("TK-A-012", "th-7", "ORD-A-012", 25000L, "X", "未发货大额");
        assertThat(paidReserve.ok()).isTrue();
        assertThat(orderColumn("ORD-A-012", "status")).isEqualTo("REFUND_PENDING");
        ToolResponse second = createApproval("TK-A-012", "th-8", "ORD-A-012", 25000L, "X", "重复预占");
        assertThat(second.ok()).isFalse();
        assertThat(second.ruleCode()).isEqualTo("ERR_INVALID_ORDER_STATE");
        assertThat(count("SELECT count(*) FROM approval_tasks")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM refund_records")).isEqualTo(1);
    }

    @Test
    void modifiedApprovalAmountCompletesTheReservedRefundExactlyOnce() {
        ToolResponse created = createApproval("TK-A-004", "thread-004", "ORD-A-004", 20001L,
                "HITL_AMOUNT_EXCEEDS_200_YUAN", "整单退");
        String approvalId = (String) created.data().get("approval_id");
        String refundId = (String) created.data().get("refund_id");
        decide(approvalId, "MODIFIED_AND_APPROVED", 15000L, "SUP-01");

        // Supervisor reduced the amount to 15000 cents: that now sits inside the 50.01-200.00 audited auto tier,
        // so PolicyGuard returns the audited auto rule while the reservation still records the supervisor.
        ToolResponse submitted = gateway.submitRefund(new RefundRequest("TK-A-004", "ORD-A-004", 15000L, "主管改额", approvalId));
        assertThat(submitted.ok()).isTrue();
        assertThat(submitted.decision()).isEqualTo("AUTO_APPROVE_AUDITED");
        assertThat(submitted.ruleCode()).isEqualTo("AUTO_AUDITED_50_TO_200_YUAN");
        assertThat(submitted.data().get("refund_id")).isEqualTo(refundId);
        assertThat(submitted.data().get("order_status")).isEqualTo("REFUND_PENDING");
        assertThat(submitted.data().get("refund_status")).isEqualTo("PROCESSING");
        assertThat(submitted.data().get("approval_id")).isEqualTo(approvalId);
        assertThat(submitted.data().get("approved_by")).isEqualTo("SUP-01");

        assertThat(count("SELECT count(*) FROM refund_records WHERE order_id = 'ORD-A-004'")).isEqualTo(1);
        Map<String, Object> refund = jdbc.queryForMap("SELECT * FROM refund_records WHERE refund_id = ?", refundId);
        assertThat(refund.get("status")).isEqualTo("PROCESSING");
        assertThat(((Number) refund.get("amount_cents")).longValue()).isEqualTo(15000L);
        assertThat(refund.get("rule_code")).isEqualTo("AUTO_AUDITED_50_TO_200_YUAN");
        assertThat(refund.get("approved_by")).isEqualTo("SUP-01");
        assertThat(refund.get("approval_id")).isEqualTo(approvalId);

        Map<String, Object> tx = jdbc.queryForMap("SELECT * FROM payment_transactions WHERE refund_id = ?", refundId);
        assertThat(tx.get("status")).isEqualTo("PENDING");
        assertThat(tx.get("operation_id")).isEqualTo(submitted.operationId());
        assertThat(((Number) tx.get("amount_cents")).longValue()).isEqualTo(15000L);

        assertThat(orderColumn("ORD-A-004", "status")).isEqualTo("REFUND_PENDING");
        assertThat(orderLong("ORD-A-004", "version")).isEqualTo(2L);

        ToolResponse replay = gateway.submitRefund(new RefundRequest("TK-A-004", "ORD-A-004", 15000L, "主管改额", approvalId));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.data()).isEqualTo(submitted.data());
        assertThat(count("SELECT count(*) FROM refund_records")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM payment_transactions")).isEqualTo(1);
        assertThat(orderLong("ORD-A-004", "version")).isEqualTo(2L);
    }

    @Test
    void approvalWithMismatchedAmountIsNotTreatedAsSupervisorApproval() {
        ToolResponse created = createApproval("TK-A-004", "thread-004", "ORD-A-004", 20001L,
                "HITL_AMOUNT_EXCEEDS_200_YUAN", "整单退");
        String approvalId = (String) created.data().get("approval_id");
        decide(approvalId, "APPROVED", null, "SUP-02");

        ToolResponse mismatch = gateway.submitRefund(new RefundRequest("TK-A-004", "ORD-A-004", 19000L, "改小额", approvalId));
        assertThat(mismatch.ok()).isFalse();
        assertThat(mismatch.decision()).isEqualTo("DENY");
        assertThat(mismatch.ruleCode()).isEqualTo("ERR_INVALID_ORDER_STATE");
        assertThat(count("SELECT count(*) FROM payment_transactions")).isZero();
        Map<String, Object> stillPending = jdbc.queryForMap("SELECT * FROM refund_records WHERE approval_id = ?", approvalId);
        assertThat(stillPending.get("status")).isEqualTo("PENDING_APPROVAL");
        assertThat(stillPending.get("operation_id")).isEqualTo(created.operationId());

        ToolResponse exact = gateway.submitRefund(new RefundRequest("TK-A-004", "ORD-A-004", 20001L, "按原额", approvalId));
        assertThat(exact.ok()).isTrue();
        assertThat(exact.ruleCode()).isEqualTo("SUPERVISOR_APPROVED_LARGE_AMOUNT");
        assertThat(count("SELECT count(*) FROM payment_transactions")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM refund_records")).isEqualTo(1);
    }

    @Test
    void overdueOrderUsesOverdueRuleForReservationAndApprovedSubmit() {
        ToolResponse created = createApproval("TK-A-005", "thread-005", "ORD-A-005", 3000L,
                "HITL_OVERDUE_SPECIAL_APPROVAL", "超期特批");
        assertThat(created.ok()).isTrue();
        assertThat(created.ruleCode()).isEqualTo("HITL_OVERDUE_SPECIAL_APPROVAL");
        String approvalId = (String) created.data().get("approval_id");
        decide(approvalId, "APPROVED", null, "SUP-03");

        ToolResponse submitted = gateway.submitRefund(new RefundRequest("TK-A-005", "ORD-A-005", 3000L, "超期特批", approvalId));
        assertThat(submitted.ok()).isTrue();
        assertThat(submitted.decision()).isEqualTo("AUTO_APPROVE_AUDITED");
        assertThat(submitted.ruleCode()).isEqualTo("SUPERVISOR_APPROVED_OVERDUE");
        assertThat(jdbc.queryForObject("SELECT prev_order_status FROM refund_records WHERE approval_id = ?", String.class, approvalId))
                .isEqualTo("DELIVERED");
    }

    @Test
    void cancelReservationRollsBackOrderRefundAndApprovalAndThenApprovalIsVoid() {
        ToolResponse created = createApproval("TK-A-005", "thread-005", "ORD-A-005", 3000L,
                "HITL_OVERDUE_SPECIAL_APPROVAL", "超期特批");
        String approvalId = (String) created.data().get("approval_id");
        String refundId = (String) created.data().get("refund_id");

        ToolResponse cancelled = gateway.cancelRefundReservation(new CancelReservationRequest("TK-A-005", "ORD-A-005", approvalId));
        assertThat(cancelled.ok()).isTrue();
        assertThat(cancelled.decision()).isEqualTo("CANCELLED");
        assertThat(cancelled.ruleCode()).isEqualTo("RESERVATION_CANCELLED");
        assertThat(cancelled.data().get("order_status")).isEqualTo("DELIVERED");
        assertThat(cancelled.data().get("refund_status")).isEqualTo("CANCELLED");
        assertThat(cancelled.data().get("approval_status")).isEqualTo("CANCELLED");

        assertThat(orderColumn("ORD-A-005", "status")).isEqualTo("DELIVERED");
        assertThat(orderLong("ORD-A-005", "version")).isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT status FROM refund_records WHERE refund_id = ?", String.class, refundId))
                .isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT status FROM approval_tasks WHERE approval_id = ?", String.class, approvalId))
                .isEqualTo("CANCELLED");

        ToolResponse replay = gateway.cancelRefundReservation(new CancelReservationRequest("TK-A-005", "ORD-A-005", approvalId));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.data()).isEqualTo(cancelled.data());
        assertThat(orderLong("ORD-A-005", "version")).isEqualTo(2L);

        // The cancelled approval can no longer authorise a refund; the order is back to DELIVERED and overdue, so HITL is required again.
        ToolResponse afterCancel = gateway.submitRefund(new RefundRequest("TK-A-005", "ORD-A-005", 3000L, "用已取消审批", approvalId));
        assertThat(afterCancel.ok()).isFalse();
        assertThat(afterCancel.decision()).isEqualTo("REQUIRE_HITL");
        assertThat(afterCancel.ruleCode()).isEqualTo("HITL_OVERDUE_SPECIAL_APPROVAL");
        assertThat(count("SELECT count(*) FROM payment_transactions")).isZero();
    }

    @Test
    void cancelReservationRejectsMissingOrAlreadyCompletedReservations() {
        ToolResponse noReservation = gateway.cancelRefundReservation(new CancelReservationRequest("TK-A-001", "ORD-A-001", "AP-NOPE"));
        assertThat(noReservation.ok()).isFalse();
        assertThat(noReservation.ruleCode()).isEqualTo("ERR_RESERVATION_NOT_FOUND");

        ToolResponse created = createApproval("TK-A-004", "thread-004", "ORD-A-004", 20001L,
                "HITL_AMOUNT_EXCEEDS_200_YUAN", "整单退");
        String approvalId = (String) created.data().get("approval_id");
        decide(approvalId, "APPROVED", null, "SUP-01");
        ToolResponse submitted = gateway.submitRefund(new RefundRequest("TK-A-004", "ORD-A-004", 20001L, "整单退", approvalId));
        assertThat(submitted.ok()).isTrue();

        ToolResponse tooLate = gateway.cancelRefundReservation(new CancelReservationRequest("TK-A-004", "ORD-A-004", approvalId));
        assertThat(tooLate.ok()).isFalse();
        assertThat(tooLate.ruleCode()).isEqualTo("ERR_RESERVATION_NOT_CANCELLABLE");
        assertThat(orderColumn("ORD-A-004", "status")).isEqualTo("REFUND_PENDING");
    }

    private ToolResponse createApproval(String ticketId, String threadId, String orderId, long amountCents,
                                        String ruleCode, String reason) {
        return gateway.createApprovalTask(new ApprovalTaskRequest(ticketId, threadId, orderId, amountCents, ruleCode, reason));
    }

    private void decide(String approvalId, String status, Long approvedAmountCents, String supervisorId) {
        int updated = jdbc.update(
                "UPDATE approval_tasks SET status = ?, approved_amount_cents = ?, supervisor_id = ?, "
                        + "supervisor_comment = 'ok', decided_at = now() WHERE approval_id = ? AND status = 'PENDING'",
                status, approvedAmountCents, supervisorId, approvalId);
        assertThat(updated).isEqualTo(1);
    }

    private String orderColumn(String orderId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM orders WHERE order_id = ?", String.class, orderId);
    }

    private long orderLong(String orderId, String column) {
        Long value = jdbc.queryForObject("SELECT " + column + " FROM orders WHERE order_id = ?", Long.class, orderId);
        return value == null ? 0L : value;
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
