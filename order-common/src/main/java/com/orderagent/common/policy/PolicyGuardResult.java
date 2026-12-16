package com.orderagent.common.policy;

public record PolicyGuardResult(
        PolicyDecision decision,
        String ruleCode,
        String reason,
        long approvedAmountCents,
        boolean writeAllowed
) {
    public static PolicyGuardResult autoFast(String ruleCode, String reason, long amountCents) {
        return new PolicyGuardResult(PolicyDecision.AUTO_APPROVE_FAST, ruleCode, reason, amountCents, true);
    }

    public static PolicyGuardResult autoAudited(String ruleCode, String reason, long amountCents) {
        return new PolicyGuardResult(PolicyDecision.AUTO_APPROVE_AUDITED, ruleCode, reason, amountCents, true);
    }

    public static PolicyGuardResult requireHitl(String ruleCode, String reason, long amountCents) {
        return new PolicyGuardResult(PolicyDecision.REQUIRE_HITL, ruleCode, reason, amountCents, false);
    }

    public static PolicyGuardResult deny(String ruleCode, String reason) {
        return new PolicyGuardResult(PolicyDecision.DENY, ruleCode, reason, 0L, false);
    }
}
