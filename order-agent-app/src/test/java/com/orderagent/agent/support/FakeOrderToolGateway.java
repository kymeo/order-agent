package com.orderagent.agent.support;

import com.orderagent.agent.gateway.McpToolResult;
import com.orderagent.agent.gateway.OrderToolGateway;
import com.orderagent.common.idempotency.OperationIdGenerator;
import com.orderagent.common.policy.PolicyDecision;
import com.orderagent.common.policy.PolicyGuard;
import com.orderagent.common.policy.PolicyGuardResult;
import com.orderagent.common.policy.PolicyRuleConfig;
import com.orderagent.common.policy.RefundProposal;
import com.orderagent.common.state.ApprovalStatus;
import com.orderagent.common.state.OrderStatus;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deterministic in-memory MCP seam for graph/REST tests. Uses the real PolicyGuard for evaluations.
 */
public class FakeOrderToolGateway implements OrderToolGateway {

    private final Map<String, Map<String, Object>> orders = new ConcurrentHashMap<>();
    public final List<Map<String, Object>> evaluatedRefunds = new CopyOnWriteArrayList<>();
    public final List<Map<String, Object>> submittedRefunds = new CopyOnWriteArrayList<>();
    public final List<Map<String, Object>> createdApprovals = new CopyOnWriteArrayList<>();
    public final List<Map<String, Object>> cancelledReservations = new CopyOnWriteArrayList<>();
    public final List<Map<String, Object>> updatedAddresses = new CopyOnWriteArrayList<>();
    private final Map<String, String> reservedPrevStatus = new ConcurrentHashMap<>();
    private final Map<String, InMemoryApproval> inMemoryApprovals = new ConcurrentHashMap<>();
    private final AtomicInteger sequence = new AtomicInteger();
    private final JdbcTemplate jdbc;
    private volatile CountDownLatch evaluateGate;
    private volatile CountDownLatch evaluateEntered;

    public FakeOrderToolGateway() {
        this(null);
    }

    public FakeOrderToolGateway(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        seedOrders();
    }

    public void reset() {
        evaluatedRefunds.clear();
        submittedRefunds.clear();
        createdApprovals.clear();
        cancelledReservations.clear();
        updatedAddresses.clear();
        reservedPrevStatus.clear();
        inMemoryApprovals.clear();
        sequence.set(0);
        evaluateGate = null;
        evaluateEntered = null;
        seedOrders();
    }

    /**
     * Mimics Jackson's array encoding of java.time.LocalDate over MCP JSON: [2026, 12, 5].
     */
    public void useArrayDates(boolean enabled) {
        if (!enabled) {
            seedOrders();
            return;
        }
        for (Map<String, Object> order : orders.values()) {
            for (String key : List.of("orderDate", "deliveredDate")) {
                Object value = order.get(key);
                if (value instanceof String text) {
                    LocalDate date = LocalDate.parse(text);
                    order.put(key, List.of(date.getYear(), date.getMonthValue(), date.getDayOfMonth()));
                }
            }
        }
    }

    public void blockNextEvaluate(CountDownLatch gate, CountDownLatch entered) {
        this.evaluateGate = gate;
        this.evaluateEntered = entered;
    }

    private void seedOrders() {
        orders.clear();
        orders.put("ORD-A-001", order("ORD-A-001", "SHOP_A", "USR-2001", "APPAREL", 5000, 0, "DELIVERED",
                "2026-12-05", "2026-12-14"));
        orders.put("ORD-A-004", order("ORD-A-004", "SHOP_A", "USR-2004", "APPAREL", 35000, 0, "DELIVERED",
                "2026-11-30", "2026-12-13"));
        orders.put("ORD-A-005", order("ORD-A-005", "SHOP_A", "USR-2005", "APPAREL", 9000, 0, "DELIVERED",
                "2026-11-20", "2026-11-25"));
        Map<String, Object> ordA012 = order("ORD-A-012", "SHOP_A", "USR-2012", "APPAREL", 25000, 0, "PAID",
                "2026-12-15", null);
        ordA012.put("shippingAddress", "北京市海淀区中关村大街1号");
        ordA012.put("trackingNo", null);
        ordA012.put("logisticsStatus", null);
        orders.put("ORD-A-012", ordA012);
        Map<String, Object> ordA013 = order("ORD-A-013", "SHOP_A", "USR-2013", "APPAREL", 3800, 0, "SHIPPED",
                "2026-12-14", null);
        ordA013.put("shippingAddress", "广州市越秀区中山五路90号");
        ordA013.put("logisticsStatus", "运输中");
        orders.put("ORD-A-013", ordA013);
        orders.put("ORD-A-014", order("ORD-A-014", "SHOP_A", "USR-2014", "APPAREL", 10000, 4000, "PARTIAL_REFUNDED",
                "2026-12-01", "2026-12-08"));
        orders.put("ORD-C-005", order("ORD-C-005", "SHOP_C", "USR-4005", "INTIMATE_APPAREL", 5200, 0, "DELIVERED",
                "2026-09-10", "2026-09-12"));
        orders.put("ORD-B-008", order("ORD-B-008", "SHOP_B", "USR-3008", "ELECTRONICS", 35900, 0, "DELIVERED",
                "2026-12-05", "2026-12-14"));
    }

    private Map<String, Object> order(String orderId, String shopId, String userId, String category,
                                      long paid, long refunded, String status, String orderDate, String deliveredDate) {
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("orderId", orderId);
        order.put("shopId", shopId);
        order.put("userId", userId);
        order.put("itemName", "测试商品");
        order.put("category", category);
        order.put("paidAmountCents", paid);
        order.put("refundedAmountCents", refunded);
        order.put("status", status);
        order.put("orderDate", orderDate);
        order.put("deliveredDate", deliveredDate);
        order.put("vipMember", false);
        order.put("highRiskFlag", false);
        order.put("openedPackage", false);
        order.put("shippingAddress", "杭州市西湖区文三路100号");
        order.put("trackingNo", "SF000000000001");
        order.put("logisticsStatus", "已签收");
        order.put("version", 0);
        return order;
    }

    @Override
    public McpToolResult getOrder(String orderId) {
        Map<String, Object> order = orders.get(orderId);
        if (order == null) {
            return new McpToolResult(false, null, "ERROR", "ERR_ORDER_NOT_FOUND", "Order not found: " + orderId,
                    Map.of(), false);
        }
        return new McpToolResult(true, null, "OK", null, "ok", order, false);
    }

    @Override
    public McpToolResult getRefundStatus(String orderId) {
        return getOrder(orderId);
    }

    @Override
    public McpToolResult evaluateRefundPolicy(String ticketId, String orderId, long amountCents, String reason,
                                              String evaluationDate) {
        CountDownLatch gate = evaluateGate;
        CountDownLatch entered = evaluateEntered;
        if (gate != null) {
            evaluateGate = null;
            evaluateEntered = null;
            entered.countDown();
            try {
                gate.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
        Map<String, Object> evalCall = new LinkedHashMap<>();
        evalCall.put("ticket_id", ticketId);
        evalCall.put("order_id", orderId);
        evalCall.put("amount_cents", amountCents);
        evalCall.put("reason", reason);
        evaluatedRefunds.add(evalCall);
        Map<String, Object> order = orders.get(orderId);
        if (order == null) {
            return new McpToolResult(false, null, "ERROR", "ERR_ORDER_NOT_FOUND", "Order not found: " + orderId,
                    Map.of(), false);
        }
        String shopId = (String) order.get("shopId");
        LocalDate orderDate = toDate(order.get("orderDate"));
        LocalDate deliveredDate = order.get("deliveredDate") == null ? null : toDate(order.get("deliveredDate"));
        LocalDate evaluation = evaluationDate == null ? LocalDate.of(2026, 12, 16) : LocalDate.parse(evaluationDate);
        PolicyRuleConfig config = configFor(shopId, orderDate);
        PolicyGuardResult guard = new PolicyGuard(config).evaluateRefund(new RefundProposal(
                ticketId, orderId, shopId, (String) order.get("userId"), amountCents, reason,
                (String) order.get("category"), orderDate, deliveredDate, evaluation,
                ((Number) order.get("paidAmountCents")).longValue(),
                ((Number) order.get("refundedAmountCents")).longValue(),
                OrderStatus.valueOf((String) order.get("status")),
                Boolean.TRUE.equals(order.get("vipMember")),
                Boolean.TRUE.equals(order.get("highRiskFlag")),
                Boolean.TRUE.equals(order.get("openedPackage")),
                false, null));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("order_id", orderId);
        data.put("shop_id", shopId);
        data.put("amount_cents", amountCents);
        data.put("decision", guard.decision().name());
        data.put("rule_code", guard.ruleCode());
        data.put("reason", guard.reason());
        data.put("approved_amount_cents", guard.approvedAmountCents());
        data.put("write_allowed", guard.writeAllowed());
        data.put("policy_version", policyVersionFor(shopId, orderDate));
        data.put("evaluation_date", evaluation.toString());
        return new McpToolResult(true, null, guard.decision().name(), guard.ruleCode(), guard.reason(), data, false);
    }

    @Override
    public McpToolResult submitRefund(String ticketId, String orderId, long amountCents, String reason,
                                      String approvalId) {
        Map<String, Object> order = orders.get(orderId);
        if (order == null) {
            return new McpToolResult(false, null, "DENY", "ERR_ORDER_NOT_FOUND",
                    "Order not found: " + orderId, Map.of(), false);
        }

        boolean verifiedSupervisor = false;
        String supervisorId = null;
        if (approvalId != null && !approvalId.isBlank()) {
            VerifiedApproval verified = verifyApproval(approvalId, orderId, amountCents);
            if (verified != null && reservedPrevStatus.containsKey(orderId)
                    && "REFUND_PENDING".equals(String.valueOf(order.get("status")))) {
                verifiedSupervisor = true;
                supervisorId = verified.supervisorId();
            }
        }

        OrderStatus statusForGuard = verifiedSupervisor
                ? OrderStatus.valueOf(reservedPrevStatus.get(orderId))
                : OrderStatus.valueOf(String.valueOf(order.get("status")));
        String shopId = (String) order.get("shopId");
        LocalDate orderDate = toDate(order.get("orderDate"));
        LocalDate deliveredDate = order.get("deliveredDate") == null ? null : toDate(order.get("deliveredDate"));
        LocalDate evaluation = LocalDate.of(2026, 12, 16);
        PolicyRuleConfig config = configFor(shopId, orderDate);
        PolicyGuardResult guard = new PolicyGuard(config).evaluateRefund(new RefundProposal(
                ticketId, orderId, shopId, (String) order.get("userId"), amountCents, reason,
                (String) order.get("category"), orderDate, deliveredDate, evaluation,
                ((Number) order.get("paidAmountCents")).longValue(),
                ((Number) order.get("refundedAmountCents")).longValue(),
                statusForGuard,
                Boolean.TRUE.equals(order.get("vipMember")),
                Boolean.TRUE.equals(order.get("highRiskFlag")),
                Boolean.TRUE.equals(order.get("openedPackage")),
                verifiedSupervisor, supervisorId));

        if (guard.decision() == PolicyDecision.DENY || !guard.writeAllowed()) {
            Map<String, Object> rejectData = new LinkedHashMap<>();
            if (guard.decision() == PolicyDecision.REQUIRE_HITL) {
                rejectData.put("requires_approval", true);
                rejectData.put("requested_amount_cents", amountCents);
                rejectData.put("order_status", order.get("status"));
            }
            return new McpToolResult(false, null, guard.decision().name(), guard.ruleCode(),
                    guard.reason(), rejectData, false);
        }

        order.put("status", "REFUND_PENDING");
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("ticket_id", ticketId);
        call.put("order_id", orderId);
        call.put("amount_cents", amountCents);
        call.put("reason", reason);
        call.put("approval_id", approvalId);
        submittedRefunds.add(call);
        int id = sequence.incrementAndGet();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("refund_id", "RF-FAKE-" + id);
        data.put("txn_id", "TX-FAKE-" + id);
        data.put("order_id", orderId);
        data.put("amount_cents", amountCents);
        data.put("order_status", "REFUND_PENDING");
        data.put("refund_status", "PROCESSING");
        if (verifiedSupervisor) {
            data.put("approval_id", approvalId);
            data.put("approved_by", supervisorId);
        }
        return new McpToolResult(true, "op-fake-" + id, guard.decision().name(), guard.ruleCode(),
                "Refund submitted", data, false);
    }

    private VerifiedApproval verifyApproval(String approvalId, String orderId, long amountCents) {
        if (jdbc != null) {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT order_id, status, requested_amount_cents, approved_amount_cents, supervisor_id "
                            + "FROM approval_tasks WHERE approval_id = ?",
                    approvalId);
            if (rows.isEmpty()) {
                return null;
            }
            Map<String, Object> row = rows.get(0);
            String rowOrderId = String.valueOf(row.get("order_id"));
            String rawStatus = String.valueOf(row.get("status"));
            String supervisor = row.get("supervisor_id") == null ? null : String.valueOf(row.get("supervisor_id"));
            ApprovalStatus approvalStatus;
            try {
                approvalStatus = ApprovalStatus.valueOf(rawStatus);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
            Long effectiveAmount = null;
            if (approvalStatus == ApprovalStatus.APPROVED && row.get("requested_amount_cents") instanceof Number req) {
                effectiveAmount = req.longValue();
            } else if (approvalStatus == ApprovalStatus.MODIFIED_AND_APPROVED
                    && row.get("approved_amount_cents") instanceof Number app) {
                effectiveAmount = app.longValue();
            }
            if (orderId.equals(rowOrderId) && effectiveAmount != null && effectiveAmount == amountCents
                    && supervisor != null && !supervisor.isBlank()) {
                return new VerifiedApproval(supervisor.trim());
            }
            return null;
        }
        InMemoryApproval approval = inMemoryApprovals.get(approvalId);
        if (approval == null || !orderId.equals(approval.orderId())) {
            return null;
        }
        Long effectiveAmount = approval.status() == ApprovalStatus.APPROVED
                ? approval.requestedAmountCents()
                : approval.status() == ApprovalStatus.MODIFIED_AND_APPROVED ? approval.approvedAmountCents() : null;
        if (effectiveAmount != null && effectiveAmount == amountCents
                && approval.supervisorId() != null && !approval.supervisorId().isBlank()) {
            return new VerifiedApproval(approval.supervisorId().trim());
        }
        return null;
    }

    public void approveInMemory(String approvalId, ApprovalStatus status, Long approvedAmountCents,
                                String supervisorId) {
        InMemoryApproval existing = inMemoryApprovals.get(approvalId);
        if (existing != null) {
            inMemoryApprovals.put(approvalId, new InMemoryApproval(existing.orderId(), existing.requestedAmountCents(),
                    approvedAmountCents, status, supervisorId));
        }
    }

    private record VerifiedApproval(String supervisorId) {
    }

    private record InMemoryApproval(String orderId, long requestedAmountCents, Long approvedAmountCents,
                                    ApprovalStatus status, String supervisorId) {
    }

    @Override
    public McpToolResult createApprovalTask(String ticketId, String threadId, String orderId, long amountCents,
                                            String ruleCode, String reason) {
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("ticket_id", ticketId);
        call.put("thread_id", threadId);
        call.put("order_id", orderId);
        call.put("amount_cents", amountCents);
        call.put("rule_code", ruleCode);
        call.put("reason", reason);
        createdApprovals.add(call);
        int id = sequence.incrementAndGet();
        String approvalId = String.format("AP-FAKE-%04d", id);
        inMemoryApprovals.put(approvalId, new InMemoryApproval(orderId, amountCents, null,
                ApprovalStatus.PENDING, null));
        Map<String, Object> reservedOrder = orders.get(orderId);
        if (reservedOrder != null) {
            reservedPrevStatus.putIfAbsent(orderId, String.valueOf(reservedOrder.get("status")));
            reservedOrder.put("status", "REFUND_PENDING");
        }
        if (jdbc != null) {
            Map<String, Object> order = orders.get(orderId);
            String shopId = order == null ? "SHOP_A" : String.valueOf(order.get("shopId"));
            jdbc.update("INSERT INTO approval_tasks (approval_id, thread_id, ticket_id, order_id, shop_id, "
                            + "requested_amount_cents, rule_code, reason, status) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING')",
                    approvalId, threadId, ticketId, orderId, shopId, amountCents, ruleCode, reason);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("approval_id", approvalId);
        data.put("refund_id", "RF-FAKE-" + id);
        data.put("order_id", orderId);
        data.put("amount_cents", amountCents);
        data.put("order_status", "REFUND_PENDING");
        data.put("refund_status", "PENDING_APPROVAL");
        data.put("approval_status", "PENDING");
        return new McpToolResult(true, "op-fake-" + id, "REQUIRE_HITL", ruleCode, "Approval task created",
                data, false);
    }

    @Override
    public McpToolResult cancelRefundReservation(String ticketId, String orderId, String approvalId) {
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("ticket_id", ticketId);
        call.put("order_id", orderId);
        call.put("approval_id", approvalId);
        cancelledReservations.add(call);
        Map<String, Object> order = orders.get(orderId);
        if (order != null) {
            String prev = reservedPrevStatus.remove(orderId);
            if (prev != null) {
                order.put("status", prev);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("approval_id", approvalId);
        data.put("order_id", orderId);
        data.put("order_status", "DELIVERED");
        data.put("refund_status", "CANCELLED");
        data.put("approval_status", "CANCELLED");
        return new McpToolResult(true, "op-fake-cancel", "CANCELLED", null, "Reservation cancelled", data, false);
    }

    @Override
    public McpToolResult updateShippingAddress(String ticketId, String orderId, String newAddress) {
        String normalizedAddress = newAddress == null ? "" : newAddress.trim();
        String operationId = OperationIdGenerator.generate(
                ticketId, orderId, "update_shipping_address", Map.of("newAddress", normalizedAddress));
        Map<String, Object> order = orders.get(orderId);
        if (order == null) {
            return new McpToolResult(false, operationId, "DENY", "ERR_ORDER_NOT_FOUND",
                    "Order not found: " + orderId, Map.of(), false);
        }
        PolicyGuardResult guard = new PolicyGuard().evaluateAddressChange(
                OrderStatus.valueOf(String.valueOf(order.get("status"))), normalizedAddress);
        if (guard.decision() == PolicyDecision.DENY) {
            return new McpToolResult(false, operationId, guard.decision().name(), guard.ruleCode(),
                    guard.reason(), Map.of(), false);
        }
        order.put("shippingAddress", normalizedAddress);
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("ticket_id", ticketId);
        call.put("order_id", orderId);
        call.put("new_address", normalizedAddress);
        call.put("operation_id", operationId);
        updatedAddresses.add(call);
        return new McpToolResult(true, operationId, guard.decision().name(), guard.ruleCode(), guard.reason(),
                Map.of("order_id", orderId, "shipping_address", normalizedAddress), false);
    }

    @Override
    public McpToolResult createAfterSalesTicket(String ticketId, String orderId, String userId, String type,
                                                String summary) {
        return new McpToolResult(true, "op-fake-ticket", "CREATED", null, "ok",
                Map.of("ticket_id", ticketId, "order_id", orderId, "status", "OPEN"), false);
    }

    private LocalDate toDate(Object value) {
        if (value instanceof List<?> parts && parts.size() == 3) {
            return LocalDate.of(((Number) parts.get(0)).intValue(), ((Number) parts.get(1)).intValue(),
                    ((Number) parts.get(2)).intValue());
        }
        return LocalDate.parse(String.valueOf(value));
    }

    private String policyVersionFor(String shopId, LocalDate orderDate) {
        return switch (shopId) {
            case "SHOP_A" -> orderDate.isBefore(LocalDate.of(2026, 10, 1)) ? "A-2025" : "A-2026Q4";
            case "SHOP_B" -> orderDate.isBefore(LocalDate.of(2026, 7, 1)) ? "B-2025" : "B-2026H2";
            default -> orderDate.isBefore(LocalDate.of(2026, 9, 1)) ? "C-2025" : "C-2026Q4";
        };
    }

    private PolicyRuleConfig configFor(String shopId, LocalDate orderDate) {
        return switch (shopId) {
            case "SHOP_A" -> orderDate.isBefore(LocalDate.of(2026, 10, 1))
                    ? new PolicyRuleConfig(5000, 20000, 7, 15, 30,
                    Set.of("CUSTOMIZED", "INTIMATE_APPAREL"), Set.of())
                    : new PolicyRuleConfig(5000, 20000, 15, 30, 45,
                    Set.of("CUSTOMIZED", "INTIMATE_APPAREL"), Set.of());
            case "SHOP_B" -> orderDate.isBefore(LocalDate.of(2026, 7, 1))
                    ? new PolicyRuleConfig(5000, 20000, 7, 15, 30,
                    Set.of("VIRTUAL_DIGITAL", "CUSTOMIZED"), Set.of())
                    : new PolicyRuleConfig(5000, 20000, 7, 15, 30,
                    Set.of("VIRTUAL_DIGITAL", "CUSTOMIZED", "GIFT_CARD"), Set.of("SOFTWARE"));
            default -> orderDate.isBefore(LocalDate.of(2026, 9, 1))
                    ? new PolicyRuleConfig(5000, 20000, 7, 15, 30,
                    Set.of("FRESH_FOOD"), Set.of("COSMETICS", "PERSONAL_CARE"))
                    : new PolicyRuleConfig(5000, 20000, 7, 10, 20,
                    Set.of("FRESH_FOOD", "INTIMATE_APPAREL"), Set.of("COSMETICS", "PERSONAL_CARE"));
        };
    }
}
