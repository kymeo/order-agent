package com.orderagent.agent.rag;

import java.time.LocalDate;

public record PolicyChunkSpec(
        String clauseId,
        String shopId,
        String policyVersion,
        LocalDate effectiveDate,
        LocalDate expiryDate,
        String title,
        String content,
        boolean isTable) {
}
