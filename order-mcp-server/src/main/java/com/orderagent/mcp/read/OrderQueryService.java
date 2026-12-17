package com.orderagent.mcp.read;

import com.orderagent.common.dto.OrderDto;
import com.orderagent.common.policy.PolicyGuard;
import com.orderagent.common.policy.PolicyGuardResult;
import com.orderagent.common.policy.RefundProposal;
import com.orderagent.mcp.config.OrderMcpProperties;
import com.orderagent.mcp.gateway.db.OrderRepository;
import com.orderagent.mcp.gateway.db.OrderRow;
import com.orderagent.mcp.gateway.db.PolicyRuleRepository;
import com.orderagent.mcp.gateway.db.PolicyRuleView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Read-only queries behind the MCP read tools. Never writes to the database or ledger.
 */
@Service
public class OrderQueryService {

    private final OrderRepository orderRepository;
    private final PolicyRuleRepository policyRuleRepository;
    private final JdbcTemplate jdbc;
    private final OrderMcpProperties properties;

    public OrderQueryService(OrderRepository orderRepository,
                             PolicyRuleRepository policyRuleRepository,
                             JdbcTemplate jdbc,
                             OrderMcpProperties properties) {
        this.orderRepository = orderRepository;
        this.policyRuleRepository = policyRuleRepository;
        this.jdbc = jdbc;
        this.properties = properties;
    }

    public ReadResult getOrder(String orderId) {
        String id = normalize(orderId);
        if (id == null) {
            return ReadResult.error("ERR_INVALID_ARGUMENT", "order_id is required");
        }
        return orderRepository.findById(id)
                .<ReadResult>map(row -> ReadResult.ok(toDto(row)))
                .orElseGet(() -> ReadResult.error("ERR_ORDER_NOT_FOUND", "Order not found: " + id));
    }

    public ReadResult listUserOrders(String userId) {
        String id = normalize(userId);
        if (id == null) {
            return ReadResult.error("ERR_INVALID_ARGUMENT", "user_id is required");
        }
        List<OrderDto> orders = orderRepository.findByUserId(id).stream().map(this::toDto).toList();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("user_id", id);
        data.put("count", orders.size());
        data.put("orders", orders);
        return ReadResult.ok(data);
    }

    public ReadResult getLogistics(String orderId) {
        String id = normalize(orderId);
        if (id == null) {
            return ReadResult.error("ERR_INVALID_ARGUMENT", "order_id is required");
        }
        Optional<OrderRow> orderOpt = orderRepository.findById(id);
        if (orderOpt.isEmpty()) {
            return ReadResult.error("ERR_ORDER_NOT_FOUND", "Order not found: " + id);
        }
        OrderRow order = orderOpt.get();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("order_id", order.orderId());
        data.put("order_status", order.status().name());
        data.put("tracking_no", order.trackingNo());
        data.put("logistics_status", order.logisticsStatus());
        data.put("shipping_address", order.shippingAddress());
        data.put("delivered_date", order.deliveredDate() == null ? null : order.deliveredDate().toString());
        return ReadResult.ok(data);
    }

    public ReadResult getRefundStatus(String orderId) {
        String id = normalize(orderId);
        if (id == null) {
            return ReadResult.error("ERR_INVALID_ARGUMENT", "order_id is required");
        }
        Optional<OrderRow> orderOpt = orderRepository.findById(id);
        if (orderOpt.isEmpty()) {
            return ReadResult.error("ERR_ORDER_NOT_FOUND", "Order not found: " + id);
        }
        OrderRow order = orderOpt.get();
        List<Map<String, Object>> refunds = jdbc.queryForList(
                "SELECT refund_id, operation_id, ticket_id, amount_cents, status, prev_order_status, rule_code, "
                        + "reason, approval_id, approved_by, created_at, updated_at FROM refund_records "
                        + "WHERE order_id = ? ORDER BY created_at DESC, refund_id",
                id);
        List<Map<String, Object>> approvals = jdbc.queryForList(
                "SELECT approval_id, thread_id, ticket_id, requested_amount_cents, approved_amount_cents, rule_code, "
                        + "reason, status, supervisor_id, supervisor_comment, created_at, decided_at "
                        + "FROM approval_tasks WHERE order_id = ? ORDER BY created_at DESC, approval_id",
                id);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("order_id", order.orderId());
        data.put("order_status", order.status().name());
        data.put("paid_amount_cents", order.paidAmountCents());
        data.put("refunded_amount_cents", order.refundedAmountCents());
        data.put("refunds", refunds);
        data.put("approvals", approvals);
        return ReadResult.ok(data);
    }

    /**
     * Zero-write deterministic evaluation using PolicyGuard with the policy version effective on the ORDER date.
     */
    public ReadResult evaluateRefundPolicy(String ticketId, String orderId, long amountCents, String reason,
                                           LocalDate evaluationDate) {
        String id = normalize(orderId);
        if (id == null) {
            return ReadResult.error("ERR_INVALID_ARGUMENT", "order_id is required");
        }
        Optional<OrderRow> orderOpt = orderRepository.findById(id);
        if (orderOpt.isEmpty()) {
            return ReadResult.error("ERR_ORDER_NOT_FOUND", "Order not found: " + id);
        }
        OrderRow order = orderOpt.get();
        Optional<PolicyRuleView> ruleOpt = policyRuleRepository.findEffectiveOn(order.shopId(), order.orderDate());
        if (ruleOpt.isEmpty()) {
            return ReadResult.error("ERR_POLICY_VERSION_MISSING",
                    "No shop policy effective on order date " + order.orderDate());
        }
        PolicyRuleView rule = ruleOpt.get();
        LocalDate evalDate = evaluationDate != null ? evaluationDate : properties.getBusinessDate();
        String safeTicket = ticketId == null ? "" : ticketId.trim();
        String safeReason = reason == null ? "" : reason.trim();
        RefundProposal proposal = new RefundProposal(
                safeTicket, order.orderId(), order.shopId(), order.userId(), amountCents, safeReason,
                order.category(), order.orderDate(), order.deliveredDate(), evalDate,
                order.paidAmountCents(), order.refundedAmountCents(), order.status(),
                order.vipMember(), order.highRiskFlag(), order.openedPackage(), false, null);
        PolicyGuardResult guard = new PolicyGuard(rule.config()).evaluateRefund(proposal);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("order_id", order.orderId());
        data.put("shop_id", order.shopId());
        data.put("amount_cents", amountCents);
        data.put("decision", guard.decision().name());
        data.put("rule_code", guard.ruleCode());
        data.put("reason", guard.reason());
        data.put("approved_amount_cents", guard.approvedAmountCents());
        data.put("write_allowed", guard.writeAllowed());
        data.put("policy_version", rule.policyVersion());
        data.put("evaluation_date", evalDate.toString());
        return ReadResult.evaluated(guard.ruleCode(), guard.reason(), data);
    }

    private OrderDto toDto(OrderRow row) {
        return new OrderDto(
                row.orderId(), row.shopId(), row.userId(), row.itemName(), row.category(),
                row.paidAmountCents(), row.refundedAmountCents(), row.status(), row.orderDate(),
                row.deliveredDate(), row.vipMember(), row.highRiskFlag(), row.openedPackage(),
                row.shippingAddress(), row.trackingNo(), row.logisticsStatus(), row.version(),
                row.updatedAt() == null ? null : row.updatedAt().toInstant());
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
