package com.orderagent.mcp.callback;

import com.orderagent.common.state.OrderStateMachine;
import com.orderagent.common.state.OrderStatus;
import com.orderagent.common.state.RefundStatus;
import com.orderagent.mcp.gateway.db.OrderRepository;
import com.orderagent.mcp.gateway.db.OrderRow;
import com.orderagent.mcp.gateway.db.PaymentTransactionRepository;
import com.orderagent.mcp.gateway.db.PaymentTxnRow;
import com.orderagent.mcp.gateway.db.RefundRepository;
import com.orderagent.mcp.gateway.db.RefundRow;
import com.orderagent.mcp.gateway.db.WalletRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/**
 * Applies a successful refund callback exactly once: payment transaction, refund record, order terminal
 * state and wallet credit all commit in one transaction; duplicates are ignored idempotently.
 */
@Service
public class RefundCallbackHandler {

    private final PaymentTransactionRepository paymentTransactionRepository;
    private final RefundRepository refundRepository;
    private final OrderRepository orderRepository;
    private final WalletRepository walletRepository;

    public RefundCallbackHandler(PaymentTransactionRepository paymentTransactionRepository,
                                 RefundRepository refundRepository,
                                 OrderRepository orderRepository,
                                 WalletRepository walletRepository) {
        this.paymentTransactionRepository = paymentTransactionRepository;
        this.refundRepository = refundRepository;
        this.orderRepository = orderRepository;
        this.walletRepository = walletRepository;
    }

    @Transactional(rollbackFor = Exception.class)
    public void handle(Map<String, Object> payload) {
        String operationId = requireText(payload, "operation_id");
        String refundId = requireText(payload, "refund_id");
        String txnId = requireText(payload, "txn_id");
        String outcome = requireText(payload, "outcome");
        if (!"SUCCESS".equals(outcome)) {
            throw new IllegalArgumentException("Unsupported refund callback outcome: " + outcome);
        }

        PaymentTxnRow txn = paymentTransactionRepository.findByTxnIdForUpdate(txnId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown payment transaction: " + txnId));
        if (!txn.refundId().equals(refundId) || !txn.operationId().equals(operationId)) {
            throw new IllegalArgumentException("Callback does not match payment transaction " + txnId);
        }
        if ("SUCCEEDED".equals(txn.status())) {
            return; // duplicate callback: already credited exactly once
        }
        if (!"PENDING".equals(txn.status())) {
            throw new IllegalStateException("Payment transaction " + txnId + " is " + txn.status() + ", expected PENDING");
        }

        RefundRow refund = refundRepository.findByIdForUpdate(refundId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown refund record: " + refundId));
        if (refund.status() != RefundStatus.PROCESSING) {
            throw new IllegalStateException("Refund " + refundId + " is " + refund.status() + ", expected PROCESSING");
        }

        OrderRow order = orderRepository.findByIdForUpdate(refund.orderId())
                .orElseThrow(() -> new IllegalArgumentException("Unknown order: " + refund.orderId()));
        if (order.status() != OrderStatus.REFUND_PENDING) {
            throw new IllegalStateException("Order " + order.orderId() + " is " + order.status() + ", expected REFUND_PENDING");
        }

        long newRefunded;
        try {
            newRefunded = Math.addExact(order.refundedAmountCents(), refund.amountCents());
        } catch (ArithmeticException e) {
            throw new IllegalStateException("Refund cumulative overflow for order " + order.orderId(), e);
        }
        if (newRefunded > order.paidAmountCents()) {
            throw new IllegalStateException("Refund " + refundId + " would exceed paid amount for order " + order.orderId());
        }
        OrderStatus nextStatus = newRefunded == order.paidAmountCents()
                ? OrderStatus.REFUNDED
                : OrderStatus.PARTIAL_REFUNDED;
        OrderStateMachine.assertTransition(OrderStatus.REFUND_PENDING, nextStatus);

        if (paymentTransactionRepository.markSucceeded(txnId) != 1) {
            throw new IllegalStateException("Payment transaction transition failed: " + txnId);
        }
        if (refundRepository.markSucceeded(refundId) != 1) {
            throw new IllegalStateException("Refund transition failed: " + refundId);
        }
        if (orderRepository.applyRefundSuccess(order.orderId(), order.version(), newRefunded, nextStatus) != 1) {
            throw new IllegalStateException("Order CAS failed for " + order.orderId());
        }
        walletRepository.credit(order.userId(), refund.amountCents());
    }

    private String requireText(Map<String, Object> payload, String key) {
        Object value = payload == null ? null : payload.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException("Callback payload missing " + key);
        }
        return String.valueOf(value).trim();
    }
}
