package com.orderagent.mcp.gateway;

import com.orderagent.common.idempotency.OperationIdGenerator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:5432/order_agent_test",
        "spring.flyway.clean-disabled=false",
        "order-mcp.callback.scheduler-enabled=false"
})
class SubmitRefundGatewayTest {

    @Autowired
    private WriteGateway gateway;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RedissonClient redissonClient;

    @Autowired
    private org.flywaydb.core.Flyway flyway;

    @BeforeAll
    static void requireTestDatabase() {
        String url = "jdbc:postgresql://localhost:5432/order_agent_test";
        assertThat(url).contains("test");
    }

    @BeforeEach
    void resetDatabase() {
        String url = jdbc.queryForObject("SELECT current_database()", String.class);
        assertThat(url).as("tests must never clean a non-test database").contains("test");
        flyway.clean();
        flyway.migrate();
    }

    @Test
    void fastAutoRefundReservesOrderAndWritesRefundTxnAndLedgerExactlyOnce() {
        ToolResponse res = submit("TK-A-001", "ORD-A-001", 5000L, "尺码不合适");

        String expectedOp = OperationIdGenerator.generate(
                "TK-A-001", "ORD-A-001", "submit_refund",
                Map.of("amountCents", 5000L, "reason", "尺码不合适"));
        assertThat(res.operationId()).isEqualTo(expectedOp).hasSize(64);
        assertThat(res.ok()).isTrue();
        assertThat(res.replayed()).isFalse();
        assertThat(res.decision()).isEqualTo("AUTO_APPROVE_FAST");
        assertThat(res.ruleCode()).isEqualTo("AUTO_FAST_UNDER_50_YUAN");

        assertThat(orderColumn("ORD-A-001", "status")).isEqualTo("REFUND_PENDING");
        assertThat(orderLong("ORD-A-001", "version")).isEqualTo(1L);
        assertThat(count("SELECT count(*) FROM refund_records WHERE operation_id = ?", expectedOp)).isEqualTo(1);
        Map<String, Object> refund = jdbc.queryForMap("SELECT * FROM refund_records WHERE operation_id = ?", expectedOp);
        assertThat(refund.get("status")).isEqualTo("PROCESSING");
        assertThat(refund.get("prev_order_status")).isEqualTo("DELIVERED");
        assertThat(((Number) refund.get("amount_cents")).longValue()).isEqualTo(5000L);
        assertThat(refund.get("rule_code")).isEqualTo("AUTO_FAST_UNDER_50_YUAN");
        assertThat(refund.get("ticket_id")).isEqualTo("TK-A-001");
        assertThat(refund.get("approval_id")).isNull();

        String refundId = (String) refund.get("refund_id");
        Map<String, Object> tx = jdbc.queryForMap("SELECT * FROM payment_transactions WHERE refund_id = ?", refundId);
        assertThat(tx.get("status")).isEqualTo("PENDING");
        assertThat(tx.get("operation_id")).isEqualTo(expectedOp);
        assertThat(((Number) tx.get("amount_cents")).longValue()).isEqualTo(5000L);
        assertThat(((Number) tx.get("attempts")).intValue()).isZero();

        Map<String, Object> ledger = jdbc.queryForMap("SELECT * FROM tool_execution_ledger WHERE operation_id = ?", expectedOp);
        assertThat(ledger.get("status")).isEqualTo("SUCCEEDED");
        assertThat(ledger.get("action")).isEqualTo("submit_refund");
        assertThat(jdbc.queryForObject("SELECT response_json::text FROM tool_execution_ledger WHERE operation_id = ?", String.class, expectedOp))
                .contains("AUTO_FAST_UNDER_50_YUAN");
        assertThat(jdbc.queryForObject("SELECT request_json::text FROM tool_execution_ledger WHERE operation_id = ?", String.class, expectedOp))
                .contains("amount_cents");

        // Redis lock must be released after the transaction commits.
        assertThat(redissonClient.getLock("lock:order:ORD-A-001").isLocked()).isFalse();
        // Wallet is credited only on payment callback, not on submit.
        assertThat(jdbc.queryForObject("SELECT balance_cents FROM buyer_wallets WHERE user_id = 'USR-2001'", Long.class)).isZero();
    }

    @Test
    void replayOfSameOperationReturnsFirstResponseWithoutExtraWrites() {
        ToolResponse first = submit("TK-A-001", "ORD-A-001", 5000L, "尺码不合适");
        ToolResponse second = submit("TK-A-001", "ORD-A-001", 5000L, "尺码不合适");

        assertThat(first.replayed()).isFalse();
        assertThat(second.replayed()).isTrue();
        assertThat(second.ok()).isEqualTo(first.ok());
        assertThat(second.operationId()).isEqualTo(first.operationId());
        assertThat(second.decision()).isEqualTo(first.decision());
        assertThat(second.ruleCode()).isEqualTo(first.ruleCode());
        assertThat(second.message()).isEqualTo(first.message());
        assertThat(second.data()).isEqualTo(first.data());

        assertThat(count("SELECT count(*) FROM refund_records")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM payment_transactions")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM tool_execution_ledger")).isEqualTo(1);
        assertThat(orderLong("ORD-A-001", "version")).isEqualTo(1L);
    }

    @Test
    void auditedTierAcceptedAndRequiresHitlRejectedWithoutWrites() {
        ToolResponse audited = submit("TK-A-002", "ORD-A-002", 5001L, "质量一般");
        assertThat(audited.ok()).isTrue();
        assertThat(audited.decision()).isEqualTo("AUTO_APPROVE_AUDITED");
        assertThat(audited.ruleCode()).isEqualTo("AUTO_AUDITED_50_TO_200_YUAN");
        assertThat(orderColumn("ORD-A-002", "status")).isEqualTo("REFUND_PENDING");

        ToolResponse hitl = submit("TK-A-004", "ORD-A-004", 20001L, "整单退");
        assertThat(hitl.ok()).isFalse();
        assertThat(hitl.decision()).isEqualTo("REQUIRE_HITL");
        assertThat(hitl.ruleCode()).isEqualTo("HITL_AMOUNT_EXCEEDS_200_YUAN");
        assertThat(hitl.replayed()).isFalse();
        assertThat(orderColumn("ORD-A-004", "status")).isEqualTo("DELIVERED");
        assertThat(count("SELECT count(*) FROM refund_records WHERE order_id = 'ORD-A-004'")).isZero();
        assertThat(count("SELECT count(*) FROM payment_transactions WHERE operation_id = ?", hitl.operationId())).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM tool_execution_ledger WHERE operation_id = ?", String.class, hitl.operationId()))
                .isEqualTo("REJECTED");

        ToolResponse hitlReplay = submit("TK-A-004", "ORD-A-004", 20001L, "整单退");
        assertThat(hitlReplay.replayed()).isTrue();
        assertThat(hitlReplay.decision()).isEqualTo("REQUIRE_HITL");
        assertThat(hitlReplay.ruleCode()).isEqualTo("HITL_AMOUNT_EXCEEDS_200_YUAN");
    }

    @Test
    void physicallyDeniesBlacklistCumulativeOverflowOverdueMaxTerminalStateAndBadAmounts() {
        assertDenied(submit("TK-A-009", "ORD-A-009", 3000L, "定制款"), "ERR_NON_RETURNABLE_CATEGORY");
        assertDenied(submit("TK-A-010", "ORD-A-010", 3000L, "内衣"), "ERR_NON_RETURNABLE_CATEGORY");
        assertDenied(submit("TK-A-014", "ORD-A-014", 7000L, "超可退余额"), "ERR_EXCEEDS_PAID_AMOUNT");
        assertDenied(submit("TK-A-006", "ORD-A-006", 3000L, "超硬上限"), "ERR_EXCEEDS_MAX_WINDOW");
        assertDenied(submit("TK-A-016", "ORD-A-016", 1000L, "终态订单"), "ERR_INVALID_ORDER_STATE");
        assertDenied(submit("TK-A-001", "ORD-A-001", 0L, "零金额"), "ERR_INVALID_AMOUNT");
        assertDenied(submit("TK-A-001", "ORD-A-001", -100L, "负金额"), "ERR_INVALID_AMOUNT");
        assertDenied(submit("TK-GHOST", "ORD-NOT-EXIST", 1000L, "不存在的订单"), "ERR_ORDER_NOT_FOUND");
        assertDenied(submit("", "ORD-A-001", 1000L, "空工单号"), "ERR_INVALID_ARGUMENT");

        // Overdue (within hard max) and high-risk still route to HITL, never write.
        ToolResponse overdue = submit("TK-A-005", "ORD-A-005", 3000L, "超期特批");
        assertThat(overdue.decision()).isEqualTo("REQUIRE_HITL");
        assertThat(overdue.ruleCode()).isEqualTo("HITL_OVERDUE_SPECIAL_APPROVAL");
        ToolResponse risky = submit("TK-A-008", "ORD-A-008", 3000L, "高风险");
        assertThat(risky.decision()).isEqualTo("REQUIRE_HITL");
        assertThat(risky.ruleCode()).isEqualTo("HITL_HIGH_RISK_ORDER");
        assertThat(orderColumn("ORD-A-005", "status")).isEqualTo("DELIVERED");
        assertThat(orderColumn("ORD-A-008", "status")).isEqualTo("DELIVERED");
    }

    @Test
    void picksPolicyVersionEffectiveOnOrderDateNotLatestVersion() {
        // ORD-B-004: GIFT_CARD ordered 2026-05-05 -> B-2025 where GIFT_CARD is still returnable;
        // it is far beyond the 30-day hard window, so the denial must come from the window rule,
        // not from the B-2026H2-only GIFT_CARD blacklist.
        ToolResponse oldVersion = submit("TK-B-004", "ORD-B-004", 2000L, "旧版本政策");
        assertThat(oldVersion.decision()).isEqualTo("DENY");
        assertThat(oldVersion.ruleCode()).isEqualTo("ERR_EXCEEDS_MAX_WINDOW");

        // ORD-B-003: same category ordered 2026-08-12 -> B-2026H2 where GIFT_CARD is non-returnable.
        ToolResponse newVersion = submit("TK-B-003", "ORD-B-003", 2000L, "新版本政策");
        assertThat(newVersion.decision()).isEqualTo("DENY");
        assertThat(newVersion.ruleCode()).isEqualTo("ERR_NON_RETURNABLE_CATEGORY");

        // ORD-B-001: opened SOFTWARE ordered 2026-08-01 -> B-2026H2 blocks opened software.
        ToolResponse openedSoftware = submit("TK-B-001", "ORD-B-001", 3000L, "已拆封软件");
        assertThat(openedSoftware.decision()).isEqualTo("DENY");
        assertThat(openedSoftware.ruleCode()).isEqualTo("ERR_OPENED_NON_RETURNABLE");
    }

    @Test
    void differentOperationOnAlreadyReservedOrderIsRejectedByStateMachine() {
        ToolResponse first = submit("TK-A-001", "ORD-A-001", 3000L, "第一次申请");
        assertThat(first.ok()).isTrue();
        ToolResponse second = submit("TK-A-001", "ORD-A-001", 1000L, "同一订单换个理由再来一次");
        assertThat(second.ok()).isFalse();
        assertThat(second.operationId()).isNotEqualTo(first.operationId());
        assertThat(second.ruleCode()).isEqualTo("ERR_INVALID_ORDER_STATE");
        assertThat(count("SELECT count(*) FROM refund_records WHERE order_id = 'ORD-A-001'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM payment_transactions")).isEqualTo(1);
    }

    @Test
    void fiftyConcurrentDuplicateSubmissionsProduceSingleRefundAndSingleLedger() throws Exception {
        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<ToolResponse>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await(10, TimeUnit.SECONDS);
                return submit("TK-A-001", "ORD-A-001", 5000L, "并发重放");
            }));
        }
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        go.countDown();
        List<ToolResponse> results = new ArrayList<>();
        for (Future<ToolResponse> f : futures) {
            results.add(f.get(30, TimeUnit.SECONDS));
        }
        pool.shutdownNow();

        long fresh = results.stream().filter(r -> !r.replayed()).count();
        long replays = results.stream().filter(ToolResponse::replayed).count();
        assertThat(fresh).isEqualTo(1);
        assertThat(replays).isEqualTo(threads - 1);
        assertThat(results).allSatisfy(r -> {
            assertThat(r.ok()).isTrue();
            assertThat(r.operationId()).hasSize(64);
            assertThat(r.decision()).isEqualTo("AUTO_APPROVE_FAST");
        });
        assertThat(count("SELECT count(*) FROM refund_records")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM payment_transactions")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM tool_execution_ledger")).isEqualTo(1);
        assertThat(orderLong("ORD-A-001", "version")).isEqualTo(1L);
        assertThat(redissonClient.getLock("lock:order:ORD-A-001").isLocked()).isFalse();
    }

    private ToolResponse submit(String ticketId, String orderId, long amountCents, String reason) {
        return gateway.submitRefund(new RefundRequest(ticketId, orderId, amountCents, reason, null));
    }

    private void assertDenied(ToolResponse res, String expectedRuleCode) {
        assertThat(res.ok()).as("rule " + expectedRuleCode).isFalse();
        assertThat(res.ruleCode()).isEqualTo(expectedRuleCode);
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
