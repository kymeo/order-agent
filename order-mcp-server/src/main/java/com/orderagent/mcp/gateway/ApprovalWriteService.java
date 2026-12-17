package com.orderagent.mcp.gateway;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orderagent.common.policy.PolicyDecision;
import com.orderagent.common.policy.PolicyGuard;
import com.orderagent.common.policy.PolicyGuardResult;
import com.orderagent.common.policy.PolicyRuleConfig;
import com.orderagent.common.policy.RefundProposal;
import com.orderagent.common.state.ApprovalStatus;
import com.orderagent.common.state.OrderStateMachine;
import com.orderagent.common.state.OrderStatus;
import com.orderagent.common.state.RefundStatus;
import com.orderagent.mcp.config.OrderMcpProperties;
import com.orderagent.mcp.gateway.db.ApprovalRepository;
import com.orderagent.mcp.gateway.db.ApprovalRow;
import com.orderagent.mcp.gateway.db.LedgerRecord;
import com.orderagent.mcp.gateway.db.LedgerRepository;
import com.orderagent.mcp.gateway.db.OrderRepository;
import com.orderagent.mcp.gateway.db.OrderRow;
import com.orderagent.mcp.gateway.db.PolicyRuleRepository;
import com.orderagent.mcp.gateway.db.RefundRepository;
import com.orderagent.mcp.gateway.db.RefundRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Transactional bean for HITL reservation lifecycle: create_approval_task and cancel_refund_reservation.
 */
@Service
public class ApprovalWriteService {

    private final OrderRepository orderRepository;
    private final LedgerRepository ledgerRepository;
    private final PolicyRuleRepository policyRuleRepository;
    private final RefundRepository refundRepository;
    private final ApprovalRepository approvalRepository;
    private final ObjectMapper objectMapper;
    private final OrderMcpProperties properties;

    public ApprovalWriteService(OrderRepository orderRepository,
                                LedgerRepository ledgerRepository,
                                PolicyRuleRepository policyRuleRepository,
                                RefundRepository refundRepository,
                                ApprovalRepository approvalRepository,
                                ObjectMapper objectMapper,
                                OrderMcpProperties properties) {
        this.orderRepository = orderRepository;
        this.ledgerRepository = ledgerRepository;
        this.policyRuleRepository = policyRuleRepository;
        this.refundRepository = refundRepository;
        this.approvalRepository = approvalRepository;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Transactional(rollbackFor = Exception.class)
    public ToolResponse createApprovalTask(String operationId, ApprovalTaskRequest request) {
        Optional<LedgerRecord> existing = ledgerRepository.find(operationId);
        if (existing.isPresent() && !"IN_PROGRESS".equals(existing.get().status())) {
            return readStoredResponse(existing.get()).asReplayed();
        }

        Optional<OrderRow> orderOpt = orderRepository.findByIdForUpdate(request.orderId());
        if (orderOpt.isEmpty()) {
            return reject(operationId, "DENY", "ERR_ORDER_NOT_FOUND",
                    "Order not found: " + request.orderId(), Map.of());
        }
        OrderRow order = orderOpt.get();

        Optional<PolicyRuleConfig> ruleConfig = policyRuleRepository.findConfigEffectiveOn(order.shopId(), order.orderDate());
        if (ruleConfig.isEmpty()) {
            return reject(operationId, "DENY", "ERR_POLICY_VERSION_MISSING",
                    "No shop policy effective on order date " + order.orderDate(), Map.of());
        }

        RefundProposal proposal = new RefundProposal(
                request.ticketId(), order.orderId(), order.shopId(), order.userId(),
                request.amountCents(), request.reason(), order.category(), order.orderDate(), order.deliveredDate(),
                properties.getBusinessDate(), order.paidAmountCents(), order.refundedAmountCents(), order.status(),
                order.vipMember(), order.highRiskFlag(), order.openedPackage(), false, null);
        PolicyGuardResult guard = new PolicyGuard(ruleConfig.get()).evaluateRefund(proposal);

        if (guard.decision() == PolicyDecision.DENY) {
            return reject(operationId, guard.decision().name(), guard.ruleCode(), guard.reason(), Map.of());
        }
        if (guard.decision() != PolicyDecision.REQUIRE_HITL) {
            return reject(operationId, "DENY", "ERR_APPROVAL_NOT_REQUIRED",
                    "Policy decision " + guard.decision() + " does not require supervisor approval", Map.of());
        }
        if (!OrderStateMachine.canTransition(order.status(), OrderStatus.REFUND_PENDING)) {
            return reject(operationId, "DENY", "ERR_INVALID_ORDER_STATE",
                    "Order status " + order.status() + " cannot be reserved for approval", Map.of());
        }

        int transitioned = orderRepository.transitionStatus(order.orderId(), order.version(), OrderStatus.REFUND_PENDING);
        if (transitioned != 1) {
            throw new IllegalStateException("Order CAS failed for " + order.orderId());
        }

        String approvalId = "AP-" + operationId.substring(0, 20);
        String refundId = "RF-" + operationId.substring(0, 20);
        approvalRepository.insertPending(approvalId, request.threadId(), request.ticketId(), order.orderId(),
                order.shopId(), request.amountCents(), guard.ruleCode(), request.reason());
        refundRepository.insertPendingApproval(refundId, operationId, request.ticketId(), order.orderId(),
                request.amountCents(), order.status().name(), guard.ruleCode(), request.reason(), approvalId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("approval_id", approvalId);
        data.put("refund_id", refundId);
        data.put("order_id", order.orderId());
        data.put("amount_cents", request.amountCents());
        data.put("order_status", OrderStatus.REFUND_PENDING.name());
        data.put("refund_status", RefundStatus.PENDING_APPROVAL.name());
        data.put("approval_status", ApprovalStatus.PENDING.name());

        ToolResponse response = new ToolResponse(
                true, operationId, guard.decision().name(), guard.ruleCode(), guard.reason(), data, false);
        ledgerRepository.finalizeOperation(operationId, "SUCCEEDED", writeJson(response));
        return response;
    }

    @Transactional(rollbackFor = Exception.class)
    public ToolResponse cancelRefundReservation(String operationId, CancelReservationRequest request) {
        Optional<LedgerRecord> existing = ledgerRepository.find(operationId);
        if (existing.isPresent() && !"IN_PROGRESS".equals(existing.get().status())) {
            return readStoredResponse(existing.get()).asReplayed();
        }

        Optional<OrderRow> orderOpt = orderRepository.findByIdForUpdate(request.orderId());
        if (orderOpt.isEmpty()) {
            return reject(operationId, "DENY", "ERR_ORDER_NOT_FOUND",
                    "Order not found: " + request.orderId(), Map.of());
        }
        OrderRow order = orderOpt.get();

        Optional<ApprovalRow> approvalOpt = approvalRepository.findByIdForUpdate(request.approvalId());
        if (approvalOpt.isEmpty() || !approvalOpt.get().orderId().equals(order.orderId())) {
            return reject(operationId, "DENY", "ERR_RESERVATION_NOT_FOUND",
                    "Approval reservation not found for order " + request.orderId(), Map.of());
        }
        ApprovalRow approval = approvalOpt.get();
        if (approval.status() == ApprovalStatus.CANCELLED) {
            return reject(operationId, "DENY", "ERR_RESERVATION_NOT_CANCELLABLE",
                    "Approval " + approval.approvalId() + " is already cancelled", Map.of());
        }

        Optional<RefundRow> refundOpt = refundRepository.findByApprovalIdForUpdate(approval.approvalId());
        if (refundOpt.isEmpty()) {
            return reject(operationId, "DENY", "ERR_RESERVATION_NOT_FOUND",
                    "Refund record not found for approval " + approval.approvalId(), Map.of());
        }
        RefundRow refund = refundOpt.get();
        if (refund.status() != RefundStatus.PENDING_APPROVAL || order.status() != OrderStatus.REFUND_PENDING) {
            return reject(operationId, "DENY", "ERR_RESERVATION_NOT_CANCELLABLE",
                    "Reservation is no longer pending for approval " + approval.approvalId(), Map.of());
        }

        OrderStatus previous = refund.prevOrderStatus();
        if (!OrderStateMachine.canTransition(OrderStatus.REFUND_PENDING, previous)) {
            return reject(operationId, "DENY", "ERR_INVALID_ORDER_STATE",
                    "Order status REFUND_PENDING cannot be restored to " + previous, Map.of());
        }

        int transitioned = orderRepository.transitionStatus(order.orderId(), order.version(), previous);
        if (transitioned != 1) {
            throw new IllegalStateException("Order CAS failed for " + order.orderId());
        }
        int refundCancelled = refundRepository.cancel(refund.refundId());
        if (refundCancelled != 1) {
            throw new IllegalStateException("Refund cancellation failed: " + refund.refundId());
        }
        approvalRepository.cancelIfOpen(approval.approvalId());
        String approvalStatusAfter = approval.status() == ApprovalStatus.REJECTED
                ? ApprovalStatus.REJECTED.name()
                : ApprovalStatus.CANCELLED.name();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("approval_id", approval.approvalId());
        data.put("refund_id", refund.refundId());
        data.put("order_id", order.orderId());
        data.put("order_status", previous.name());
        data.put("refund_status", RefundStatus.CANCELLED.name());
        data.put("approval_status", approvalStatusAfter);

        ToolResponse response = new ToolResponse(
                true, operationId, "CANCELLED", "RESERVATION_CANCELLED",
                "Reservation cancelled; order restored to " + previous, data, false);
        ledgerRepository.finalizeOperation(operationId, "SUCCEEDED", writeJson(response));
        return response;
    }

    private ToolResponse reject(String operationId, String decision, String ruleCode, String message,
                                Map<String, Object> data) {
        ToolResponse response = new ToolResponse(false, operationId, decision, ruleCode, message, data, false);
        ledgerRepository.finalizeOperation(operationId, "REJECTED", writeJson(response));
        return response;
    }

    private ToolResponse readStoredResponse(LedgerRecord record) {
        try {
            return objectMapper.readValue(record.responseJson(), ToolResponse.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt ledger response for operation " + record.operationId(), e);
        }
    }

    private String writeJson(ToolResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize tool response", e);
        }
    }
}
