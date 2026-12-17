package com.orderagent.mcp.read;

import com.orderagent.common.dto.OrderDto;
import com.orderagent.common.state.OrderStatus;
import com.orderagent.mcp.gateway.ApprovalTaskRequest;
import com.orderagent.mcp.gateway.RefundRequest;
import com.orderagent.mcp.gateway.ToolResponse;
import com.orderagent.mcp.gateway.WriteGateway;
import com.orderagent.mcp.tools.OrderMcpTools;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:5432/order_agent_test",
        "spring.flyway.clean-disabled=false",
        "order-mcp.callback.scheduler-enabled=false"
})
class OrderReadToolsTest {

    @Autowired
    private OrderMcpTools tools;

    @Autowired
    private ToolCallbackProvider toolCallbackProvider;

    @Autowired
    private WriteGateway gateway;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Flyway flyway;

    @BeforeEach
    void resetDatabase() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).contains("test");
        flyway.clean();
        flyway.migrate();
    }

    @Test
    void toolCallbackProviderExposesAllTenContractToolsWithSnakeCaseArguments() {
        ToolCallback[] callbacks = toolCallbackProvider.getToolCallbacks();
        Set<String> names = Arrays.stream(callbacks)
                .map(callback -> callback.getToolDefinition().name())
                .collect(Collectors.toSet());
        assertThat(names).containsExactlyInAnyOrder(
                "get_order", "list_user_orders", "get_logistics", "get_refund_status", "evaluate_refund_policy",
                "submit_refund", "create_approval_task", "cancel_refund_reservation",
                "update_shipping_address", "create_after_sales_ticket");

        ToolCallback submitRefund = callback(callbacks, "submit_refund");
        assertThat(submitRefund.getToolDefinition().inputSchema())
                .contains("ticket_id", "order_id", "amount_cents", "reason", "approval_id");
        ToolCallback evaluate = callback(callbacks, "evaluate_refund_policy");
        assertThat(evaluate.getToolDefinition().inputSchema()).contains("evaluation_date");
        ToolCallback approval = callback(callbacks, "create_approval_task");
        assertThat(approval.getToolDefinition().inputSchema())
                .contains("ticket_id", "thread_id", "order_id", "amount_cents", "rule_code", "reason");
        ToolCallback address = callback(callbacks, "update_shipping_address");
        assertThat(address.getToolDefinition().inputSchema()).contains("new_address");
        ToolCallback ticket = callback(callbacks, "create_after_sales_ticket");
        assertThat(ticket.getToolDefinition().inputSchema()).contains("user_id", "type", "summary");
    }

    @Test
    void getOrderListLogisticsAndMissingOrderReadsSeedData() {
        ReadResult order = tools.get_order("ORD-A-001");
        assertThat(order.ok()).isTrue();
        OrderDto dto = (OrderDto) order.data();
        assertThat(dto.orderId()).isEqualTo("ORD-A-001");
        assertThat(dto.shopId()).isEqualTo("SHOP_A");
        assertThat(dto.userId()).isEqualTo("USR-2001");
        assertThat(dto.category()).isEqualTo("APPAREL");
        assertThat(dto.paidAmountCents()).isEqualTo(5000L);
        assertThat(dto.status()).isEqualTo(OrderStatus.DELIVERED);

        ReadResult missing = tools.get_order("ORD-NOPE");
        assertThat(missing.ok()).isFalse();
        assertThat(missing.ruleCode()).isEqualTo("ERR_ORDER_NOT_FOUND");

        ReadResult userOrders = tools.list_user_orders("USR-2001");
        assertThat(userOrders.ok()).isTrue();
        Map<String, Object> userData = asMap(userOrders.data());
        assertThat(userData.get("user_id")).isEqualTo("USR-2001");
        @SuppressWarnings("unchecked")
        List<OrderDto> orders = (List<OrderDto>) userData.get("orders");
        assertThat(orders).extracting(OrderDto::orderId).containsExactly("ORD-A-001");

        Map<String, Object> logistics = asMap(tools.get_logistics("ORD-A-001").data());
        assertThat(logistics.get("tracking_no")).isEqualTo("SF202612140001");
        assertThat(logistics.get("logistics_status")).isEqualTo("已签收");
        Map<String, Object> paidLogistics = asMap(tools.get_logistics("ORD-A-012").data());
        assertThat(paidLogistics.get("tracking_no")).isNull();
        assertThat(tools.get_logistics("ORD-NOPE").ruleCode()).isEqualTo("ERR_ORDER_NOT_FOUND");
    }

    @Test
    void getRefundStatusReflectsSubmittedRefundAndPendingApproval() {
        Map<String, Object> before = asMap(tools.get_refund_status("ORD-A-014").data());
        assertThat(before.get("order_status")).isEqualTo("PARTIAL_REFUNDED");
        assertThat(((Number) before.get("refunded_amount_cents")).longValue()).isEqualTo(4000L);
        assertThat((List<?>) before.get("refunds")).isEmpty();

        ToolResponse submitted = gateway.submitRefund(new RefundRequest("TK-A-001", "ORD-A-001", 5000L, "尺码不合适", null));
        assertThat(submitted.ok()).isTrue();
        Map<String, Object> afterSubmit = asMap(tools.get_refund_status("ORD-A-001").data());
        assertThat(afterSubmit.get("order_status")).isEqualTo("REFUND_PENDING");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> refunds = (List<Map<String, Object>>) afterSubmit.get("refunds");
        assertThat(refunds).hasSize(1);
        assertThat(refunds.get(0).get("status")).isEqualTo("PROCESSING");
        assertThat(refunds.get(0).get("operation_id")).isEqualTo(submitted.operationId());
        assertThat(((Number) refunds.get(0).get("amount_cents")).longValue()).isEqualTo(5000L);

        ToolResponse approval = gateway.createApprovalTask(new ApprovalTaskRequest(
                "TK-A-004", "thread-004", "ORD-A-004", 20001L, "HITL_AMOUNT_EXCEEDS_200_YUAN", "整单退"));
        assertThat(approval.ok()).isTrue();
        Map<String, Object> pending = asMap(tools.get_refund_status("ORD-A-004").data());
        assertThat(pending.get("order_status")).isEqualTo("REFUND_PENDING");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> approvals = (List<Map<String, Object>>) pending.get("approvals");
        assertThat(approvals).hasSize(1);
        assertThat(approvals.get(0).get("status")).isEqualTo("PENDING");
        assertThat(((Number) approvals.get(0).get("requested_amount_cents")).longValue()).isEqualTo(20001L);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pendingRefunds = (List<Map<String, Object>>) pending.get("refunds");
        assertThat(pendingRefunds).hasSize(1);
        assertThat(pendingRefunds.get(0).get("status")).isEqualTo("PENDING_APPROVAL");
        assertThat(pendingRefunds.get(0).get("approval_id")).isEqualTo(asMap(approval.data()).get("approval_id"));
    }

    @Test
    void evaluateRefundPolicyIsZeroWriteAndSelectsPolicyVersionByOrderDate() {
        ReadResult fast = tools.evaluate_refund_policy("TK-A-001", "ORD-A-001", 5000L, "尺码不合适", null);
        assertThat(fast.ok()).isTrue();
        Map<String, Object> fastData = asMap(fast.data());
        assertThat(fastData.get("decision")).isEqualTo("AUTO_APPROVE_FAST");
        assertThat(fastData.get("rule_code")).isEqualTo("AUTO_FAST_UNDER_50_YUAN");
        assertThat(fastData.get("write_allowed")).isEqualTo(true);
        assertThat(fastData.get("policy_version")).isEqualTo("A-2026Q4");
        assertThat(fastData.get("evaluation_date")).isEqualTo("2026-12-16");
        assertThat(((Number) fastData.get("approved_amount_cents")).longValue()).isEqualTo(5000L);

        // Zero writes: no ledger row, order untouched.
        assertThat(count("SELECT count(*) FROM tool_execution_ledger")).isZero();
        assertThat(count("SELECT count(*) FROM refund_records")).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_id = 'ORD-A-001'", String.class)).isEqualTo("DELIVERED");
        assertThat(jdbc.queryForObject("SELECT version FROM orders WHERE order_id = 'ORD-A-001'", Long.class)).isZero();

        // ORD-A-019 was ordered 2026-09-20, so A-2025 (7-day window) applies even though the current date is in Q4.
        Map<String, Object> oldPolicyOverdue = asMap(tools.evaluate_refund_policy(
                "TK-A-019", "ORD-A-019", 3000L, "超期", "2026-10-08").data());
        assertThat(oldPolicyOverdue.get("policy_version")).isEqualTo("A-2025");
        assertThat(oldPolicyOverdue.get("decision")).isEqualTo("REQUIRE_HITL");
        assertThat(oldPolicyOverdue.get("rule_code")).isEqualTo("HITL_OVERDUE_SPECIAL_APPROVAL");
        Map<String, Object> oldPolicyInWindow = asMap(tools.evaluate_refund_policy(
                "TK-A-019", "ORD-A-019", 3000L, "期限内", "2026-10-02").data());
        assertThat(oldPolicyInWindow.get("decision")).isEqualTo("AUTO_APPROVE_FAST");

        // ORD-B-004: GIFT_CARD under B-2025 is returnable; ORD-B-003 under B-2026H2 is blacklisted.
        Map<String, Object> giftCard2025 = asMap(tools.evaluate_refund_policy(
                "TK-B-004", "ORD-B-004", 20000L, "旧政策", "2026-05-08").data());
        assertThat(giftCard2025.get("policy_version")).isEqualTo("B-2025");
        assertThat(giftCard2025.get("decision")).isEqualTo("AUTO_APPROVE_AUDITED");
        Map<String, Object> giftCard2026 = asMap(tools.evaluate_refund_policy(
                "TK-B-003", "ORD-B-003", 2000L, "新政策", "2026-08-14").data());
        assertThat(giftCard2026.get("policy_version")).isEqualTo("B-2026H2");
        assertThat(giftCard2026.get("decision")).isEqualTo("DENY");
        assertThat(giftCard2026.get("rule_code")).isEqualTo("ERR_NON_RETURNABLE_CATEGORY");

        // ORD-C-006: INTIMATE_APPAREL allowed under C-2025; ORD-C-005 blacklisted under C-2026Q4.
        Map<String, Object> intimate2025 = asMap(tools.evaluate_refund_policy(
                "TK-C-006", "ORD-C-006", 4000L, "旧政策", "2026-05-06").data());
        assertThat(intimate2025.get("policy_version")).isEqualTo("C-2025");
        assertThat(intimate2025.get("decision")).isEqualTo("AUTO_APPROVE_FAST");
        Map<String, Object> intimate2026 = asMap(tools.evaluate_refund_policy(
                "TK-C-005", "ORD-C-005", 3000L, "新政策", null).data());
        assertThat(intimate2026.get("policy_version")).isEqualTo("C-2026Q4");
        assertThat(intimate2026.get("decision")).isEqualTo("DENY");
        assertThat(intimate2026.get("rule_code")).isEqualTo("ERR_NON_RETURNABLE_CATEGORY");

        // VIP 10-day window under C-2026Q4: 10 days is still compliant.
        Map<String, Object> vip = asMap(tools.evaluate_refund_policy(
                "TK-C-007", "ORD-C-007", 3000L, "VIP", null).data());
        assertThat(vip.get("decision")).isEqualTo("AUTO_APPROVE_FAST");

        // Invalid amount is denied by the guard without writes; unknown order returns explicit error.
        Map<String, Object> zeroAmount = asMap(tools.evaluate_refund_policy(
                "TK-A-001", "ORD-A-001", 0L, "零金额", null).data());
        assertThat(zeroAmount.get("decision")).isEqualTo("DENY");
        assertThat(zeroAmount.get("rule_code")).isEqualTo("ERR_INVALID_AMOUNT");
        ReadResult missing = tools.evaluate_refund_policy("TK-X", "ORD-NOPE", 1000L, "x", null);
        assertThat(missing.ok()).isFalse();
        assertThat(missing.ruleCode()).isEqualTo("ERR_ORDER_NOT_FOUND");
        assertThat(count("SELECT count(*) FROM tool_execution_ledger")).isZero();
    }

    private ToolCallback callback(ToolCallback[] callbacks, String name) {
        return Arrays.stream(callbacks)
                .filter(cb -> cb.getToolDefinition().name().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing MCP tool " + name));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
