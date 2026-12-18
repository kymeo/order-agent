package com.orderagent.mcp.callback;

import com.orderagent.mcp.gateway.ApprovalTaskRequest;
import com.orderagent.mcp.gateway.RefundRequest;
import com.orderagent.mcp.gateway.ToolResponse;
import com.orderagent.mcp.gateway.WriteGateway;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:5432/order_agent_test",
        "spring.flyway.clean-disabled=false",
        "order-mcp.callback.scheduler-enabled=false",
        "order-mcp.callback.max-attempts=3",
        "order-mcp.callback.base-backoff-ms=5",
        "order-mcp.callback.claim-min-idle-ms=10"
})
class RefundCallbackFlowTest {

    private static final String STREAM = "stream:refund:callback";
    private static final String GROUP = "refund-callback-group";

    @Autowired
    private WriteGateway gateway;

    @Autowired
    private RefundCallbackConsumer consumer;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private Flyway flyway;

    @BeforeEach
    void reset() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).contains("test");
        flyway.clean();
        flyway.migrate();
        redis.delete(STREAM);
    }

    @Test
    void successfulCallbackFinalizesOrderRefundTxnAndCreditsWallet() {
        ToolResponse submitted = gateway.submitRefund(new RefundRequest("TK-A-001", "ORD-A-001", 5000L, "尺码不合适", null));
        assertThat(submitted.ok()).isTrue();
        assertThat(consumer.pollOnce()).isGreaterThanOrEqualTo(1);

        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_id = 'ORD-A-001'", String.class)).isEqualTo("REFUNDED");
        assertThat(jdbc.queryForObject("SELECT refunded_amount_cents FROM orders WHERE order_id = 'ORD-A-001'", Long.class)).isEqualTo(5000L);
        assertThat(jdbc.queryForObject("SELECT status FROM refund_records WHERE operation_id = ?", String.class, submitted.operationId()))
                .isEqualTo("SUCCEEDED");
        Map<String, Object> tx = jdbc.queryForMap("SELECT * FROM payment_transactions WHERE operation_id = ?", submitted.operationId());
        assertThat(tx.get("status")).isEqualTo("SUCCEEDED");
        assertThat(((Number) tx.get("attempts")).intValue()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT balance_cents FROM buyer_wallets WHERE user_id = 'USR-2001'", Long.class))
                .isEqualTo(5000L);
    }

    @Test
    void duplicateCallbackDoesNotDoubleCreditWalletOrAdvanceAttempts() {
        ToolResponse submitted = gateway.submitRefund(new RefundRequest("TK-A-001", "ORD-A-001", 5000L, "尺码不合适", null));
        assertThat(submitted.ok()).isTrue();
        consumer.pollOnce();

        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("operation_id", submitted.operationId());
        payload.put("refund_id", (String) submitted.data().get("refund_id"));
        payload.put("txn_id", (String) submitted.data().get("txn_id"));
        payload.put("outcome", "SUCCESS");
        payload.put("amount_cents", "5000");
        redis.opsForStream().add(StreamRecords.string(payload).withStreamKey(STREAM));
        consumer.pollOnce();

        assertThat(jdbc.queryForObject("SELECT balance_cents FROM buyer_wallets WHERE user_id = 'USR-2001'", Long.class))
                .isEqualTo(5000L);
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_id = 'ORD-A-001'", String.class)).isEqualTo("REFUNDED");
        assertThat(jdbc.queryForObject("SELECT attempts FROM payment_transactions WHERE operation_id = ?", Integer.class, submitted.operationId()))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT refunded_amount_cents FROM orders WHERE order_id = 'ORD-A-001'", Long.class)).isEqualTo(5000L);
        assertThat(count("SELECT count(*) FROM refund_callback_dlq")).isZero();
    }

    @Test
    void partialRefundsAccumulateUntilOrderBecomesFullyRefunded() {
        ToolResponse first = gateway.submitRefund(new RefundRequest("TK-A-002", "ORD-A-002", 5001L, "第一批", null));
        assertThat(first.ok()).isTrue();
        consumer.pollOnce();
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_id = 'ORD-A-002'", String.class)).isEqualTo("PARTIAL_REFUNDED");
        assertThat(jdbc.queryForObject("SELECT refunded_amount_cents FROM orders WHERE order_id = 'ORD-A-002'", Long.class)).isEqualTo(5001L);
        assertThat(jdbc.queryForObject("SELECT balance_cents FROM buyer_wallets WHERE user_id = 'USR-2002'", Long.class)).isEqualTo(5001L);

        ToolResponse second = gateway.submitRefund(new RefundRequest("TK-A-002", "ORD-A-002", 9999L, "剩余金额", null));
        assertThat(second.ok()).isTrue();
        consumer.pollOnce();
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_id = 'ORD-A-002'", String.class)).isEqualTo("REFUNDED");
        assertThat(jdbc.queryForObject("SELECT refunded_amount_cents FROM orders WHERE order_id = 'ORD-A-002'", Long.class)).isEqualTo(15000L);
        assertThat(jdbc.queryForObject("SELECT balance_cents FROM buyer_wallets WHERE user_id = 'USR-2002'", Long.class)).isEqualTo(15000L);
        assertThat(count("SELECT count(*) FROM payment_transactions WHERE refund_id IS NOT NULL")).isEqualTo(2);
    }

    @Test
    void supervisorApprovedSubmitAlsoCompletesThroughCallback() {
        ToolResponse created = gateway.createApprovalTask(new ApprovalTaskRequest(
                "TK-A-004", "thread-004", "ORD-A-004", 20001L, "HITL_AMOUNT_EXCEEDS_200_YUAN", "整单退"));
        String approvalId = (String) created.data().get("approval_id");
        jdbc.update("UPDATE approval_tasks SET status = 'APPROVED', approved_amount_cents = requested_amount_cents, "
                + "supervisor_id = 'SUP-01', decided_at = now() WHERE approval_id = ?", approvalId);
        ToolResponse submitted = gateway.submitRefund(new RefundRequest("TK-A-004", "ORD-A-004", 20001L, "整单退", approvalId));
        assertThat(submitted.ok()).isTrue();
        consumer.pollOnce();

        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_id = 'ORD-A-004'", String.class)).isEqualTo("PARTIAL_REFUNDED");
        assertThat(jdbc.queryForObject("SELECT refunded_amount_cents FROM orders WHERE order_id = 'ORD-A-004'", Long.class)).isEqualTo(20001L);
        assertThat(jdbc.queryForObject("SELECT balance_cents FROM buyer_wallets WHERE user_id = 'USR-2004'", Long.class)).isEqualTo(20001L);
        assertThat(jdbc.queryForObject("SELECT status FROM refund_records WHERE approval_id = ?", String.class, approvalId))
                .isEqualTo("SUCCEEDED");
    }

    @Test
    void unknownCallbackRetriesThenLandsInDlqAndIsAcknowledged() {
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("operation_id", "op-bad");
        bad.put("refund_id", "RF-NOPE");
        bad.put("txn_id", "TX-NOPE");
        bad.put("outcome", "SUCCESS");
        bad.put("amount_cents", "100");
        redis.opsForStream().add(StreamRecords.string(bad).withStreamKey(STREAM));

        assertThat(consumer.pollOnce()).isEqualTo(1);

        Map<String, Object> dlq = jdbc.queryForMap("SELECT * FROM refund_callback_dlq");
        assertThat(dlq.get("operation_id")).isEqualTo("op-bad");
        assertThat(((Number) dlq.get("attempts")).intValue()).isEqualTo(3);
        assertThat((String) dlq.get("last_error")).contains("TX-NOPE");
        assertThat(jdbc.queryForObject("SELECT payload_json::text FROM refund_callback_dlq", String.class)).contains("RF-NOPE");

        // The message was acknowledged after DLQ insertion: polling again must not duplicate it.
        assertThat(consumer.pollOnce()).isZero();
        assertThat(count("SELECT count(*) FROM refund_callback_dlq")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM buyer_wallets WHERE balance_cents <> 0")).isZero();
    }

    @Test
    void reclaimsPendingCallbackFromDeadConsumerViaXAutoClaim() throws Exception {
        ToolResponse submitted = gateway.submitRefund(new RefundRequest("TK-A-001", "ORD-A-001", 5000L, "尺码不合适", null));
        assertThat(submitted.ok()).isTrue();

        consumer.ensureGroup();
        List<MapRecord<String, Object, Object>> deadConsumerRead = redis.opsForStream().read(
                Consumer.from(GROUP, "dead-consumer-1"),
                StreamReadOptions.empty().count(10),
                StreamOffset.create(STREAM, ReadOffset.lastConsumed()));
        assertThat(deadConsumerRead).hasSize(1);

        PendingMessagesSummary pendingBefore = redis.opsForStream().pending(STREAM, GROUP);
        assertThat(pendingBefore).isNotNull();
        assertThat(pendingBefore.getTotalPendingMessages()).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_id = 'ORD-A-001'", String.class))
                .isEqualTo("REFUND_PENDING");
        assertThat(jdbc.queryForObject("SELECT balance_cents FROM buyer_wallets WHERE user_id = 'USR-2001'", Long.class))
                .isZero();

        Thread.sleep(25L);

        int processed = consumer.pollOnce();
        assertThat(processed).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_id = 'ORD-A-001'", String.class))
                .isEqualTo("REFUNDED");
        assertThat(jdbc.queryForObject("SELECT refunded_amount_cents FROM orders WHERE order_id = 'ORD-A-001'", Long.class))
                .isEqualTo(5000L);
        assertThat(jdbc.queryForObject("SELECT status FROM refund_records WHERE operation_id = ?", String.class, submitted.operationId()))
                .isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT status FROM payment_transactions WHERE operation_id = ?", String.class, submitted.operationId()))
                .isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT balance_cents FROM buyer_wallets WHERE user_id = 'USR-2001'", Long.class))
                .isEqualTo(5000L);

        PendingMessagesSummary pendingAfter = redis.opsForStream().pending(STREAM, GROUP);
        assertThat(pendingAfter).isNotNull();
        assertThat(pendingAfter.getTotalPendingMessages()).isZero();
        assertThat(consumer.pollOnce()).isZero();
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
