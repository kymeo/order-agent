package com.orderagent.common.policy;

import com.orderagent.common.state.OrderStateMachine;
import com.orderagent.common.state.OrderStatus;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure Java deterministic Policy Guard.
 * LLM outputs are untrusted proposals only; every state-mutating tool MUST pass this guard.
 */
public final class PolicyGuard {

    private final PolicyRuleConfig config;

    public PolicyGuard() {
        this(PolicyRuleConfig.defaults());
    }

    public PolicyGuard(PolicyRuleConfig config) {
        this.config = Objects.requireNonNull(config, "config must not be null");
    }

    public PolicyGuardResult evaluateRefund(RefundProposal proposal) {
        Objects.requireNonNull(proposal, "proposal must not be null");

        if (proposal.orderId() == null || proposal.orderId().isBlank()) {
            return PolicyGuardResult.deny("ERR_INVALID_ORDER_ID", "Order ID is required");
        }
        if (proposal.requestedAmountCents() <= 0L) {
            return PolicyGuardResult.deny("ERR_INVALID_AMOUNT", "Refund amount must be positive integer cents");
        }
        if (proposal.paidAmountCents() <= 0L || proposal.alreadyRefundedCents() < 0L) {
            return PolicyGuardResult.deny("ERR_CORRUPT_ORDER_AMOUNT", "Order monetary fields are invalid");
        }
        if (proposal.orderStatus() == null || !OrderStateMachine.canRequestRefund(proposal.orderStatus())) {
            return PolicyGuardResult.deny(
                    "ERR_INVALID_ORDER_STATE",
                    "Order status " + proposal.orderStatus() + " does not permit refund"
            );
        }

        long cumulativeRefundCents;
        try {
            cumulativeRefundCents = Math.addExact(proposal.alreadyRefundedCents(), proposal.requestedAmountCents());
        } catch (ArithmeticException ex) {
            return PolicyGuardResult.deny("ERR_AMOUNT_OVERFLOW", "Cumulative refund overflow");
        }
        if (cumulativeRefundCents > proposal.paidAmountCents()) {
            return PolicyGuardResult.deny(
                    "ERR_EXCEEDS_PAID_AMOUNT",
                    "Cumulative refund " + cumulativeRefundCents + " exceeds paid amount " + proposal.paidAmountCents()
            );
        }

        String normalizedCategory = proposal.category() == null
                ? ""
                : proposal.category().trim().toUpperCase(Locale.ROOT);

        if (config.unconditionalNonReturnableCategories().contains(normalizedCategory)) {
            return PolicyGuardResult.deny(
                    "ERR_NON_RETURNABLE_CATEGORY",
                    "Category " + normalizedCategory + " is non-returnable by policy"
            );
        }
        if (proposal.openedPackage() && config.openedNonReturnableCategories().contains(normalizedCategory)) {
            return PolicyGuardResult.deny(
                    "ERR_OPENED_NON_RETURNABLE",
                    "Opened item in category " + normalizedCategory + " is non-returnable"
            );
        }

        // Verified supervisor approval may override HITL-eligible conditions (amount > 200 yuan, overdue <= 30d, high risk),
        // but NEVER overrides monetary invariants, terminal states, or non-returnable category blacklists above.
        boolean hasVerifiedSupervisor = proposal.supervisorApproved()
                && proposal.supervisorId() != null
                && !proposal.supervisorId().isBlank();

        long daysSinceDelivery = computeDaysSinceDelivery(proposal.deliveredDate(), proposal.evaluationDate());
        int allowedDays = proposal.vipMember() ? config.vipReturnDays() : config.standardReturnDays();

        if (daysSinceDelivery > config.overdueHitlMaxDays()) {
            return PolicyGuardResult.deny(
                    "ERR_EXCEEDS_MAX_WINDOW",
                    "Days since delivery (" + daysSinceDelivery + ") exceeds hard max " + config.overdueHitlMaxDays()
            );
        }

        if (daysSinceDelivery > allowedDays) {
            if (hasVerifiedSupervisor) {
                return PolicyGuardResult.autoAudited(
                        "SUPERVISOR_APPROVED_OVERDUE",
                        "Supervisor " + proposal.supervisorId() + " approved overdue refund (" + daysSinceDelivery + "d)",
                        proposal.requestedAmountCents()
                );
            }
            return PolicyGuardResult.requireHitl(
                    "HITL_OVERDUE_SPECIAL_APPROVAL",
                    "Delivered " + daysSinceDelivery + " days ago (limit " + allowedDays + "d); requires supervisor HITL",
                    proposal.requestedAmountCents()
            );
        }

        if (proposal.highRiskFlag()) {
            if (hasVerifiedSupervisor) {
                return PolicyGuardResult.autoAudited(
                        "SUPERVISOR_APPROVED_HIGH_RISK",
                        "Supervisor " + proposal.supervisorId() + " approved high-risk refund",
                        proposal.requestedAmountCents()
                );
            }
            return PolicyGuardResult.requireHitl(
                    "HITL_HIGH_RISK_ORDER",
                    "Order/account flagged high risk; requires supervisor HITL",
                    proposal.requestedAmountCents()
            );
        }

        if (proposal.requestedAmountCents() > config.auditedAutoMaxCents()) {
            if (hasVerifiedSupervisor) {
                return PolicyGuardResult.autoAudited(
                        "SUPERVISOR_APPROVED_LARGE_AMOUNT",
                        "Supervisor " + proposal.supervisorId() + " approved large refund " + proposal.requestedAmountCents() + " cents",
                        proposal.requestedAmountCents()
                );
            }
            return PolicyGuardResult.requireHitl(
                    "HITL_AMOUNT_EXCEEDS_200_YUAN",
                    "Refund " + proposal.requestedAmountCents() + " cents exceeds auto threshold " + config.auditedAutoMaxCents(),
                    proposal.requestedAmountCents()
            );
        }

        if (proposal.requestedAmountCents() <= config.fastAutoMaxCents()) {
            return PolicyGuardResult.autoFast(
                    "AUTO_FAST_UNDER_50_YUAN",
                    "Compliant refund within 50.00 RMB fast auto-refund threshold",
                    proposal.requestedAmountCents()
            );
        }

        return PolicyGuardResult.autoAudited(
                "AUTO_AUDITED_50_TO_200_YUAN",
                "Compliant refund in 50.01-200.00 RMB audited auto-refund tier",
                proposal.requestedAmountCents()
        );
    }

    public PolicyGuardResult evaluateAddressChange(OrderStatus status, String newAddress) {
        if (newAddress == null || newAddress.isBlank() || newAddress.trim().length() < 6) {
            return PolicyGuardResult.deny("ERR_INVALID_ADDRESS", "Shipping address is invalid or too short");
        }
        if (status != OrderStatus.PAID) {
            return PolicyGuardResult.deny(
                    "ERR_ADDRESS_CHANGE_AFTER_SHIPMENT",
                    "Shipping address can only be modified while order status is PAID (current: " + status + ")"
            );
        }
        return PolicyGuardResult.autoFast("AUTO_ADDRESS_UPDATE", "Order not shipped; address update allowed", 0L);
    }

    private long computeDaysSinceDelivery(LocalDate deliveredDate, LocalDate evaluationDate) {
        if (deliveredDate == null) {
            return 0L;
        }
        LocalDate eval = evaluationDate != null ? evaluationDate : LocalDate.now();
        long days = ChronoUnit.DAYS.between(deliveredDate, eval);
        return Math.max(0L, days);
    }
}
