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
import com.orderagent.mcp.gateway.db.PaymentTransactionRepository;
import com.orderagent.mcp.gateway.db.PolicyRuleRepository;
import com.orderagent.mcp.gateway.db.RefundRepository;
import com.orderagent.mcp.gateway.db.RefundRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Independent transactional bean for the submit_refund write path.
 * Must never be invoked through self-invocation, must never wrap LLM/HTTP calls, and always rolls back
 * for any exception so the ledger row returns to IN_PROGRESS for a safe retry.
 */
@Service
public class RefundWriteService {

    private final OrderRepository orderRepository;
    private final LedgerRepository ledgerRepository;
    private final PolicyRuleRepository policyRuleRepository;
    private final RefundRepository refundRepository;
    private final ApprovalRepository approvalRepository;
    private final PaymentTransactionRepository paymentTransactionRepository;
    private final ObjectMapper objectMapper;
    private final OrderMcpProperties properties;

    public RefundWriteService(OrderRepository orderRepository,
                              LedgerRepository ledgerRepository,
                              PolicyRuleRepository policyRuleRepository,
                              RefundRepository refundRepository,
                              ApprovalRepository approvalRepository,
                              PaymentTransactionRepository paymentTransactionRepository,
                              ObjectMapper objectMapper,
                              OrderMcpProperties properties) {
        this.orderRepository = orderRepository;
        this.ledgerRepository = ledgerRepository;
        this.policyRuleRepository = policyRuleRepository;
        this.refundRepository = refundRepository;
        this.approvalRepository = approvalRepository;
        this.paymentTransactionRepository = paymentTransactionRepository;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Transactional(rollbackFor = Exception.class)
    public ToolResponse submitRefund(String operationId, RefundRequest request) {
        // A concurrent duplicate may have finalized this operation while we waited for the order lock.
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

        boolean verifiedSupervisor = false;
        String supervisorId = null;
        RefundRow reservation = null;
        if (request.approvalId() != null) {
            Optional<ApprovalRow> approvalOpt = approvalRepository.findByIdForUpdate(request.approvalId());
            if (approvalOpt.isPresent()) {
                ApprovalRow approval = approvalOpt.get();
                boolean statusOk = approval.status() == ApprovalStatus.APPROVED
                        || approval.status() == ApprovalStatus.MODIFIED_AND_APPROVED;
                boolean orderOk = order.orderId().equals(approval.orderId());
                Long effectiveAmount = null;
                if (approval.status() == ApprovalStatus.APPROVED) {
                    effectiveAmount = approval.requestedAmountCents();
                } else if (approval.status() == ApprovalStatus.MODIFIED_AND_APPROVED) {
                    effectiveAmount = approval.approvedAmountCents();
                }
                boolean amountOk = effectiveAmount != null && effectiveAmount == request.amountCents();
                boolean supervisorOk = approval.supervisorId() != null && !approval.supervisorId().isBlank();
                if (statusOk && orderOk && amountOk && supervisorOk) {
                    verifiedSupervisor = true;
                    supervisorId = approval.supervisorId().trim();
                    reservation = refundRepository.findByApprovalIdForUpdate(approval.approvalId()).orElse(null);
                }
            }
        }

        OrderStatus statusForGuard = order.status();
        if (verifiedSupervisor) {
            if (reservation == null) {
                return reject(operationId, "DENY", "ERR_APPROVAL_RESERVATION_MISSING",
                        "No refund reservation found for approval " + request.approvalId(), Map.of());
            }
            if (reservation.status() != RefundStatus.PENDING_APPROVAL
                    || order.status() != OrderStatus.REFUND_PENDING) {
                return reject(operationId, "DENY", "ERR_INVALID_ORDER_STATE",
                        "Reservation for approval " + request.approvalId() + " is no longer pending", Map.of());
            }
            // The reservation itself moved the order to REFUND_PENDING; the guard must evaluate
            // the pre-reservation status together with the verified supervisor approval.
            statusForGuard = reservation.prevOrderStatus();
        }

        Optional<PolicyRuleConfig> ruleConfig = policyRuleRepository.findConfigEffectiveOn(order.shopId(), order.orderDate());
        if (ruleConfig.isEmpty()) {
            return reject(operationId, "DENY", "ERR_POLICY_VERSION_MISSING",
                    "No shop policy effective on order date " + order.orderDate(), Map.of());
        }

        RefundProposal proposal = new RefundProposal(
                request.ticketId(), order.orderId(), order.shopId(), order.userId(),
                request.amountCents(), request.reason(), order.category(), order.orderDate(), order.deliveredDate(),
                properties.getBusinessDate(), order.paidAmountCents(), order.refundedAmountCents(), statusForGuard,
                order.vipMember(), order.highRiskFlag(), order.openedPackage(), verifiedSupervisor, supervisorId);
        PolicyGuardResult guard = new PolicyGuard(ruleConfig.get()).evaluateRefund(proposal);

        if (guard.decision() == PolicyDecision.DENY) {
            return reject(operationId, guard.decision().name(), guard.ruleCode(), guard.reason(), Map.of());
        }
        if (!guard.writeAllowed()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("requires_approval", true);
            data.put("requested_amount_cents", request.amountCents());
            data.put("order_status", order.status().name());
            return reject(operationId, guard.decision().name(), guard.ruleCode(), guard.reason(), data);
        }

        String txnId = "TX-" + operationId.substring(0, 20);
        if (verifiedSupervisor) {
            int promoted = refundRepository.promoteToProcessing(reservation.refundId(), request.amountCents(),
                    guard.ruleCode(), request.reason(), supervisorId);
            if (promoted != 1) {
                throw new IllegalStateException("Refund reservation promotion failed: " + reservation.refundId());
            }
            int bumped = orderRepository.bumpVersion(order.orderId(), order.version());
            if (bumped != 1) {
                throw new IllegalStateException("Order CAS failed for " + order.orderId());
            }
            paymentTransactionRepository.insertPending(txnId, reservation.refundId(), operationId, request.amountCents());

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("refund_id", reservation.refundId());
            data.put("txn_id", txnId);
            data.put("order_id", order.orderId());
            data.put("amount_cents", request.amountCents());
            data.put("order_status", OrderStatus.REFUND_PENDING.name());
            data.put("refund_status", RefundStatus.PROCESSING.name());
            data.put("approval_id", request.approvalId());
            data.put("approved_by", supervisorId);
            ToolResponse response = new ToolResponse(
                    true, operationId, guard.decision().name(), guard.ruleCode(), guard.reason(), data, false);
            ledgerRepository.finalizeOperation(operationId, "SUCCEEDED", writeJson(response));
            return response;
        }

        if (!OrderStateMachine.canTransition(order.status(), OrderStatus.REFUND_PENDING)) {
            return reject(operationId, "DENY", "ERR_INVALID_ORDER_STATE",
                    "Order status " + order.status() + " cannot transition to REFUND_PENDING", Map.of());
        }

        // State-machine CAS under the row lock: PAID/SHIPPED/DELIVERED/PARTIAL_REFUNDED -> REFUND_PENDING.
        int updated = orderRepository.transitionStatus(order.orderId(), order.version(), OrderStatus.REFUND_PENDING);
        if (updated != 1) {
            throw new IllegalStateException("Order CAS failed for " + order.orderId());
        }

        String refundId = "RF-" + operationId.substring(0, 20);
        refundRepository.insertProcessing(refundId, operationId, request.ticketId(), order.orderId(),
                request.amountCents(), order.status().name(), guard.ruleCode(), request.reason(), null, null);
        paymentTransactionRepository.insertPending(txnId, refundId, operationId, request.amountCents());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("refund_id", refundId);
        data.put("txn_id", txnId);
        data.put("order_id", order.orderId());
        data.put("amount_cents", request.amountCents());
        data.put("order_status", OrderStatus.REFUND_PENDING.name());
        data.put("refund_status", RefundStatus.PROCESSING.name());

        ToolResponse response = new ToolResponse(
                true, operationId, guard.decision().name(), guard.ruleCode(), guard.reason(), data, false);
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
