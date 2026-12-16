package com.orderagent.common.dto;

import java.time.LocalDate;

public record PolicyCitationDto(
        String clauseId,
        String shopId,
        String policyVersion,
        LocalDate effectiveDate,
        String title,
        String contentSnippet,
        double score,
        String retrievalMode
) {
}
