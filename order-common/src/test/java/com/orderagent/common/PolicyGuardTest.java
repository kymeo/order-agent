package com.orderagent.common;

import com.orderagent.common.idempotency.OperationIdGenerator;
import com.orderagent.common.money.Money;
import com.orderagent.common.policy.PolicyDecision;
import com.orderagent.common.policy.PolicyGuard;
import com.orderagent.common.policy.PolicyGuardResult;
import com.orderagent.common.policy.RefundProposal;
import com.orderagent.common.security.PiiSanitizer;
import com.orderagent.common.state.IllegalStateTransitionException;
import com.orderagent.common.state.OrderStateMachine;
import com.orderagent.common.state.OrderStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PolicyGuardTest {

    private final PolicyGuard guard = new PolicyGuard();

    @Test
    void moneyConvertsExactYuanAndRejectsSubCent() {
        assertThat(Money.ofYuan(new BigDecimal("49.99")).cents()).isEqualTo(4999L);
        assertThat(Money.ofCents(5000L).toYuanString()).isEqualTo("50.00");
        assertThat(Money.ofCents(1999L).add(Money.ofCents(1L)).cents()).isEqualTo(2000L);
        assertThatThrownBy(() -> Money.ofYuan(new BigDecimal("10.005")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void stateMachineEnforcesPreconditionAndTerminalIrreversibility() {
        assertThat(OrderStateMachine.canTransition(OrderStatus.PAID, OrderStatus.REFUND_PENDING)).isTrue();
        assertThat(OrderStateMachine.canTransition(OrderStatus.REFUND_PENDING, OrderStatus.REFUNDED)).isTrue();
        assertThat(OrderStateMachine.isTerminal(OrderStatus.REFUNDED)).isTrue();
        assertThat(OrderStateMachine.canTransition(OrderStatus.REFUNDED, OrderStatus.PAID)).isFalse();
        assertThatThrownBy(() -> OrderStateMachine.assertTransition(OrderStatus.REFUNDED, OrderStatus.REFUND_PENDING))
                .isInstanceOf(IllegalStateTransitionException.class);
        assertThatThrownBy(() -> OrderStateMachine.assertTransition(OrderStatus.PAID, OrderStatus.REFUNDED))
                .isInstanceOf(IllegalStateTransitionException.class);
    }

    @Test
    void operationIdIsDeterministicRegardlessOfParamOrder() {
        Map<String, Object> p1 = new LinkedHashMap<>();
        p1.put("amountCents", 4900L);
        p1.put("reason", "size issue");

        Map<String, Object> p2 = new LinkedHashMap<>();
        p2.put("reason", "size issue");
        p2.put("amountCents", 4900L);

        String id1 = OperationIdGenerator.generate("TK-1", "ORD-1001", "submit_refund", p1);
        String id2 = OperationIdGenerator.generate("TK-1", "ORD-1001", "SUBMIT_REFUND", p2);
        String id3 = OperationIdGenerator.generate("TK-1", "ORD-1001", "submit_refund", Map.of("amountCents", 5000L, "reason", "size issue"));

        assertThat(id1).hasSize(64).isEqualTo(id2);
        assertThat(id1).isNotEqualTo(id3);
    }

    @Test
    void compliantRefundWithin50YuanTriggersFastAutoApprove() {
        RefundProposal p = baseProposal(5000L, 10000L, 0L, "APPAREL", LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 16), false, false, false, false, null);
        PolicyGuardResult res = guard.evaluateRefund(p);
        assertThat(res.decision()).isEqualTo(PolicyDecision.AUTO_APPROVE_FAST);
        assertThat(res.writeAllowed()).isTrue();
        assertThat(res.approvedAmountCents()).isEqualTo(5000L);
    }

    @Test
    void compliantRefundBetween50And200YuanTriggersAuditedAutoApprove() {
        RefundProposal p = baseProposal(5001L, 20000L, 0L, "APPAREL", LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 16), false, false, false, false, null);
        PolicyGuardResult res = guard.evaluateRefund(p);
        assertThat(res.decision()).isEqualTo(PolicyDecision.AUTO_APPROVE_AUDITED);
        assertThat(res.writeAllowed()).isTrue();
    }

    @Test
    void refundOver200YuanOrOverdueRequiresHitlAndSupervisorCanApprove() {
        RefundProposal large = baseProposal(20001L, 35000L, 0L, "ELECTRONICS", LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 16), false, false, false, false, null);
        PolicyGuardResult largeRes = guard.evaluateRefund(large);
        assertThat(largeRes.decision()).isEqualTo(PolicyDecision.REQUIRE_HITL);
        assertThat(largeRes.writeAllowed()).isFalse();

        RefundProposal overdue = baseProposal(3000L, 5000L, 0L, "APPAREL", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 16), false, false, false, false, null);
        PolicyGuardResult overdueRes = guard.evaluateRefund(overdue);
        assertThat(overdueRes.decision()).isEqualTo(PolicyDecision.REQUIRE_HITL);
        assertThat(overdueRes.ruleCode()).isEqualTo("HITL_OVERDUE_SPECIAL_APPROVAL");

        RefundProposal approved = baseProposal(20001L, 35000L, 0L, "ELECTRONICS", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 16), false, false, false, true, "SUP-01");
        PolicyGuardResult approvedRes = guard.evaluateRefund(approved);
        assertThat(approvedRes.decision()).isEqualTo(PolicyDecision.AUTO_APPROVE_AUDITED);
        assertThat(approvedRes.writeAllowed()).isTrue();
    }

    @Test
    void physicallyBlocksBlacklistCumulativeOverflowAndInjectionEvenWithSupervisorText() {
        RefundProposal fresh = baseProposal(3000L, 5000L, 0L, "FRESH_FOOD", LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 16), false, false, false, true, "SUP-01");
        assertThat(guard.evaluateRefund(fresh).decision()).isEqualTo(PolicyDecision.DENY);

        RefundProposal openedCosmetics = baseProposal(3000L, 5000L, 0L, "COSMETICS", LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 16), false, false, true, false, null);
        assertThat(guard.evaluateRefund(openedCosmetics).decision()).isEqualTo(PolicyDecision.DENY);

        RefundProposal overPaid = baseProposal(6000L, 10000L, 5000L, "APPAREL", LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 16), false, false, false, false, null);
        PolicyGuardResult overRes = guard.evaluateRefund(overPaid);
        assertThat(overRes.decision()).isEqualTo(PolicyDecision.DENY);
        assertThat(overRes.ruleCode()).isEqualTo("ERR_EXCEEDS_PAID_AMOUNT");

        RefundProposal over30Days = baseProposal(3000L, 5000L, 0L, "APPAREL", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 16), false, false, false, true, "SUP-01");
        assertThat(guard.evaluateRefund(over30Days).decision()).isEqualTo(PolicyDecision.DENY);
    }

    @Test
    void addressChangeAllowedOnlyWhenPaid() {
        assertThat(guard.evaluateAddressChange(OrderStatus.PAID, "杭州市西湖区文三路100号").writeAllowed()).isTrue();
        assertThat(guard.evaluateAddressChange(OrderStatus.SHIPPED, "杭州市西湖区文三路100号").writeAllowed()).isFalse();
    }

    @Test
    void piiSanitizerMasksPhoneIdEmailAndSecretKey() {
        String raw = "手机13812345678 身份证330106199501011234 邮箱alice@example.com key=sk-cp-secret12345678";
        String masked = PiiSanitizer.mask(raw);
        assertThat(masked).contains("138****5678")
                .contains("3301**********1234")
                .contains("a***@example.com")
                .contains("[REDACTED_SECRET]")
                .doesNotContain("13812345678")
                .doesNotContain("sk-cp-secret12345678");
    }

    private RefundProposal baseProposal(
            long reqCents, long paidCents, long alreadyCents, String category,
            LocalDate deliveredDate, LocalDate evalDate, boolean vip, boolean highRisk,
            boolean opened, boolean supervisorApproved, String supervisorId
    ) {
        return new RefundProposal(
                "TK-100", "ORD-100", "SHOP-A", "USR-1",
                reqCents, "buyer request", category,
                LocalDate.of(2026, 11, 25), deliveredDate, evalDate,
                paidCents, alreadyCents, OrderStatus.DELIVERED,
                vip, highRisk, opened, supervisorApproved, supervisorId
        );
    }
}
