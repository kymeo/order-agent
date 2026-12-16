package com.orderagent.agent.rag;

import com.orderagent.common.dto.PolicyCitationDto;

import java.time.LocalDate;
import java.util.List;

/**
 * Contract between the graph orchestrator and the hybrid RAG module (see docs/CONTRACTS.md §7).
 * Implementations MUST pre-filter by shopId and the policy version effective on orderDate before ranking.
 */
public interface PolicyRetriever {

    enum Mode { VECTOR, KEYWORD, HYBRID }

    List<PolicyCitationDto> retrieve(String query, String shopId, LocalDate orderDate, Mode mode, int topK);
}
