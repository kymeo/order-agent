package com.orderagent.agent.rag;

import com.orderagent.agent.config.RagProperties;
import com.orderagent.agent.rag.support.RrfFusion;
import com.orderagent.common.dto.PolicyCitationDto;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hybrid policy retrieval: pre-filter by shop + orderDate, then vector / keyword / RRF fusion + deterministic rerank.
 */
@Service
public class HybridPolicyRetriever implements PolicyRetriever {

    private static final String VECTOR_SQL = "SELECT clause_id, shop_id, policy_version, effective_date, title, content, "
            + "1 - (embedding <=> CAST(? AS vector)) AS score "
            + "FROM policy_chunks "
            + "WHERE shop_id = ? AND effective_date <= ? AND (expiry_date IS NULL OR expiry_date > ?) "
            + "ORDER BY embedding <=> CAST(? AS vector) ASC, clause_id ASC LIMIT ?";

    private static final String KEYWORD_SQL = "SELECT clause_id, shop_id, policy_version, effective_date, title, content, "
            + "ts_rank(tsv, to_tsquery('simple', ?)) AS score "
            + "FROM policy_chunks "
            + "WHERE shop_id = ? AND effective_date <= ? AND (expiry_date IS NULL OR expiry_date > ?) "
            + "AND tsv @@ to_tsquery('simple', ?) "
            + "ORDER BY score DESC, clause_id ASC LIMIT ?";

    private final JdbcTemplate jdbc;
    private final EmbeddingClient embeddingClient;
    private final RagProperties properties;
    private final PolicyReranker reranker;

    public HybridPolicyRetriever(JdbcTemplate jdbc, EmbeddingClient embeddingClient,
                                 RagProperties properties, PolicyReranker reranker) {
        this.jdbc = jdbc;
        this.embeddingClient = embeddingClient;
        this.properties = properties;
        this.reranker = reranker;
    }

    @Override
    public List<PolicyCitationDto> retrieve(String query, String shopId, LocalDate orderDate, Mode mode, int topK) {
        if (query == null || query.isBlank() || shopId == null || shopId.isBlank() || orderDate == null) {
            return List.of();
        }
        Mode effectiveMode = mode == null ? Mode.HYBRID : mode;
        int limit = topK > 0 ? Math.min(topK, 20) : Math.max(1, properties.getTopK());
        return switch (effectiveMode) {
            case VECTOR -> vectorRows(query, shopId, orderDate, limit).stream()
                    .map(row -> citation(row, row.score(), "vector")).toList();
            case KEYWORD -> keywordRows(query, shopId, orderDate, limit).stream()
                    .map(row -> citation(row, row.score(), "keyword")).toList();
            case HYBRID -> hybrid(query, shopId, orderDate, limit);
        };
    }

    private List<PolicyCitationDto> hybrid(String query, String shopId, LocalDate orderDate, int limit) {
        int candidateK = Math.max(limit, Math.max(1, properties.getCandidateK()));
        List<ChunkRow> vectorRows = vectorRows(query, shopId, orderDate, candidateK);
        List<ChunkRow> keywordRows = keywordRows(query, shopId, orderDate, candidateK);
        if (vectorRows.isEmpty() && keywordRows.isEmpty()) {
            return List.of();
        }
        Map<String, ChunkRow> byClause = new LinkedHashMap<>();
        for (ChunkRow row : vectorRows) {
            byClause.putIfAbsent(row.clauseId(), row);
        }
        for (ChunkRow row : keywordRows) {
            byClause.putIfAbsent(row.clauseId(), row);
        }
        List<String> vectorIds = vectorRows.stream().map(ChunkRow::clauseId).toList();
        List<String> keywordIds = keywordRows.stream().map(ChunkRow::clauseId).toList();
        int rrfK = properties.getRrfK() > 0 ? properties.getRrfK() : RrfFusion.DEFAULT_K;
        Map<String, Double> fused = RrfFusion.scores(vectorIds, keywordIds, rrfK);
        List<PolicyReranker.Candidate> candidates = fused.entrySet().stream()
                .filter(entry -> byClause.containsKey(entry.getKey()))
                .map(entry -> new PolicyReranker.Candidate(entry.getKey(), byClause.get(entry.getKey()).title(),
                        byClause.get(entry.getKey()).content(), entry.getValue()))
                .toList();
        return reranker.rerank(query, candidates).stream()
                .limit(limit)
                .map(scored -> citation(byClause.get(scored.clauseId()), scored.score(), "hybrid"))
                .toList();
    }

    private List<ChunkRow> vectorRows(String query, String shopId, LocalDate orderDate, int limit) {
        List<float[]> vectors = embeddingClient.embed(List.of(query), EmbeddingClient.Kind.QUERY);
        if (vectors.isEmpty()) {
            return List.of();
        }
        String literal = PolicyIngestService.vectorLiteral(vectors.get(0));
        return jdbc.query(VECTOR_SQL, (resultSet, rowNum) -> mapRow(resultSet),
                literal, shopId, orderDate, orderDate, literal, limit);
    }

    private List<ChunkRow> keywordRows(String query, String shopId, LocalDate orderDate, int limit) {
        String tsQuery = PolicyTextTokenizer.toTsQuery(query);
        if (tsQuery == null) {
            return List.of();
        }
        return jdbc.query(KEYWORD_SQL, (resultSet, rowNum) -> mapRow(resultSet),
                tsQuery, shopId, orderDate, orderDate, tsQuery, limit);
    }

    private ChunkRow mapRow(java.sql.ResultSet resultSet) throws java.sql.SQLException {
        return new ChunkRow(
                resultSet.getString("clause_id"),
                resultSet.getString("shop_id"),
                resultSet.getString("policy_version"),
                resultSet.getObject("effective_date", LocalDate.class),
                resultSet.getString("title"),
                resultSet.getString("content"),
                resultSet.getDouble("score"));
    }

    private PolicyCitationDto citation(ChunkRow row, double score, String mode) {
        return new PolicyCitationDto(row.clauseId(), row.shopId(), row.policyVersion(), row.effectiveDate(),
                row.title(), row.content(), score, mode);
    }

    private record ChunkRow(String clauseId, String shopId, String policyVersion, LocalDate effectiveDate,
                            String title, String content, double score) {
    }
}
