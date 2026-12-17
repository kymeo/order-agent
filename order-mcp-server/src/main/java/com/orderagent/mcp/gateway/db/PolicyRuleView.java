package com.orderagent.mcp.gateway.db;

import com.orderagent.common.policy.PolicyRuleConfig;

import java.time.LocalDate;

public record PolicyRuleView(
        String policyVersion,
        LocalDate effectiveDate,
        LocalDate expiryDate,
        PolicyRuleConfig config) {
}
