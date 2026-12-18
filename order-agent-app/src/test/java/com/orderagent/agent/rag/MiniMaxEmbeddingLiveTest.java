package com.orderagent.agent.rag;

import com.orderagent.agent.config.RagProperties;
import com.orderagent.common.dto.PolicyCitationDto;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:5432/order_agent_test",
        "spring.flyway.clean-disabled=false",
        "spring.ai.mcp.client.enabled=false",
        "order-agent.rag.embedding.provider=minimax"
})
class MiniMaxEmbeddingLiveTest {

    @Autowired
    private EmbeddingClient embeddingClient;

    @Autowired
    private RagProperties ragProperties;

    @Autowired
    private Environment environment;

    @Autowired
    private PolicyIngestService ingestService;

    @Autowired
    private PolicyRetriever retriever;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Flyway flyway;

    @BeforeEach
    void resetDatabase() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).contains("test");
        flyway.clean();
        flyway.migrate();
    }

    @Test
    void realEmbeddingModelRanksSemanticNeighboursAndRetrievesOpenedCosmeticsClause() {
        String apiKey = ragProperties.getEmbedding().getApiKey();
        String baseUrl = ragProperties.getEmbedding().getBaseUrl();
        String envProvider = environment.getProperty("RAG_EMBEDDING_PROVIDER", "");
        boolean hasApiKey = apiKey != null && !apiKey.isBlank();
        assumeTrue(hasApiKey
                        && isMiniMaxTarget(envProvider, baseUrl)
                        && embeddingClient.provider().startsWith("minimax"),
                "MiniMax embedding endpoint/API key not configured; skipping live MiniMax embedding test");
        assertThat(embeddingClient.dimension()).isEqualTo(1536);

        List<float[]> vectors = embeddingClient.embed(
                List.of("退货政策", "退款规则与到账时间", "今天天气不错适合爬山"), EmbeddingClient.Kind.QUERY);
        assertThat(vectors).hasSize(3);
        assertThat(vectors.get(0)).hasSize(1536);
        double related = cosine(vectors.get(0), vectors.get(1));
        double unrelated = cosine(vectors.get(0), vectors.get(2));
        assertThat(related).isGreaterThan(unrelated);

        PolicyIngestService.IngestReport report = ingestService.ingest();
        assertThat(report.inserted()).isEqualTo(42);
        assertThat(report.provider()).startsWith("minimax");

        List<PolicyCitationDto> hits = retriever.retrieve("拆封过的化妆品还能不能退", "SHOP_C",
                LocalDate.of(2026, 12, 1), PolicyRetriever.Mode.HYBRID, 3);
        assertThat(hits).isNotEmpty();
        assertThat(hits.get(0).clauseId()).isEqualTo("C-2026Q4-OPEN-01");
        assertThat(hits.get(0).policyVersion()).isEqualTo("C-2026Q4");
    }

    static boolean isMiniMaxTarget(String envProvider, String baseUrl) {
        String normalizedProvider = envProvider == null ? "" : envProvider.trim().toLowerCase(Locale.ROOT);
        if ("minimax".equals(normalizedProvider)) {
            return true;
        }
        if ("openai".equals(normalizedProvider) || "hash".equals(normalizedProvider)) {
            return false;
        }
        String normalizedUrl = baseUrl == null ? "" : baseUrl.trim().toLowerCase(Locale.ROOT);
        return normalizedUrl.contains("minimax");
    }

    private double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
