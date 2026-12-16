package com.orderagent.common.policy;

import java.util.Set;

/**
 * Deterministic policy thresholds in integer cents and calendar days.
 */
public record PolicyRuleConfig(
        long fastAutoMaxCents,
        long auditedAutoMaxCents,
        int standardReturnDays,
        int vipReturnDays,
        int overdueHitlMaxDays,
        Set<String> unconditionalNonReturnableCategories,
        Set<String> openedNonReturnableCategories
) {
    public static PolicyRuleConfig defaults() {
        return new PolicyRuleConfig(
                5_000L,
                20_000L,
                7,
                15,
                30,
                Set.of("FRESH_FOOD", "CUSTOMIZED", "VIRTUAL_DIGITAL", "INTIMATE_APPAREL"),
                Set.of("COSMETICS", "PERSONAL_CARE", "OPENED_COSMETICS")
        );
    }
}
