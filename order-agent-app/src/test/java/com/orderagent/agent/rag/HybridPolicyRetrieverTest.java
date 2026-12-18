package com.orderagent.agent.rag;

import com.orderagent.agent.config.RagProperties;
import com.orderagent.common.dto.PolicyCitationDto;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:5432/order_agent_test",
        "spring.flyway.clean-disabled=false",
        "spring.ai.mcp.client.enabled=false",
        "order-agent.rag.embedding.provider=hash"
})
class HybridPolicyRetrieverTest {

    @Autowired
    private PolicyRetriever retriever;

    @Autowired
    private PolicyIngestService ingestService;

    @Autowired
    private EmbeddingClient embeddingClient;

    @Autowired
    private RagProperties ragProperties;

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
    void ingestIsIncrementalByContentHash() {
        assertThat(embeddingClient.dimension()).isEqualTo(1536);
        assertThat(embeddingClient.provider()).isEqualTo("hash");
        float[] first = embeddingClient.embed(List.of("退货政策"), EmbeddingClient.Kind.QUERY).get(0);
        float[] again = embeddingClient.embed(List.of("退货政策"), EmbeddingClient.Kind.QUERY).get(0);
        float[] other = embeddingClient.embed(List.of("拆封化妆品"), EmbeddingClient.Kind.QUERY).get(0);
        assertThat(first).hasSize(1536).containsExactly(again);
        assertThat(first).isNotEqualTo(other);

        PolicyIngestService.IngestReport firstRun = ingestService.ingest();
        assertThat(firstRun.total()).isEqualTo(42);
        assertThat(firstRun.inserted()).isEqualTo(42);
        assertThat(firstRun.updated()).isZero();
        assertThat(firstRun.skipped()).isZero();
        assertThat(firstRun.embedded()).isEqualTo(42);
        assertThat(firstRun.provider()).isEqualTo("hash");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM policy_chunks", Integer.class)).isEqualTo(42);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM policy_chunks WHERE embedding IS NOT NULL AND tsv IS NOT NULL", Integer.class))
                .isEqualTo(42);

        PolicyIngestService.IngestReport secondRun = ingestService.ingest();
        assertThat(secondRun.inserted()).isZero();
        assertThat(secondRun.updated()).isZero();
        assertThat(secondRun.skipped()).isEqualTo(42);
        assertThat(secondRun.embedded()).isZero();

        jdbc.update("UPDATE policy_chunks SET content_hash = 'stale', content = 'drifted' "
                + "WHERE clause_id = 'C-2026Q4-OPEN-01'");
        PolicyIngestService.IngestReport thirdRun = ingestService.ingest();
        assertThat(thirdRun.inserted()).isZero();
        assertThat(thirdRun.updated()).isEqualTo(1);
        assertThat(thirdRun.skipped()).isEqualTo(41);
        assertThat(thirdRun.embedded()).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT content FROM policy_chunks WHERE clause_id = 'C-2026Q4-OPEN-01'", String.class))
                .contains("化妆品");
        assertThat(jdbc.queryForObject(
                "SELECT content_hash FROM policy_chunks WHERE clause_id = 'C-2026Q4-OPEN-01'", String.class))
                .isNotEqualTo("stale");
    }

    @Test
    void prefilterUsesShopAndOrderDateBeforeRanking() {
        ingestService.ingest();

        List<PolicyCitationDto> a2025 = retriever.retrieve("退货期限 多少天", "SHOP_A",
                LocalDate.of(2026, 9, 20), PolicyRetriever.Mode.HYBRID, 5);
        assertThat(a2025).isNotEmpty().allSatisfy(citation -> {
            assertThat(citation.shopId()).isEqualTo("SHOP_A");
            assertThat(citation.policyVersion()).isEqualTo("A-2025");
            assertThat(citation.effectiveDate()).isEqualTo(LocalDate.of(2025, 1, 1));
        });
        List<PolicyCitationDto> a2026 = retriever.retrieve("退货期限 多少天", "SHOP_A",
                LocalDate.of(2026, 10, 2), PolicyRetriever.Mode.HYBRID, 5);
        assertThat(a2026).isNotEmpty().allSatisfy(citation ->
                assertThat(citation.policyVersion()).isEqualTo("A-2026Q4"));

        List<PolicyCitationDto> c2025 = retriever.retrieve("退货期限 多少天", "SHOP_C",
                LocalDate.of(2026, 8, 15), PolicyRetriever.Mode.HYBRID, 5);
        assertThat(c2025).isNotEmpty().allSatisfy(citation ->
                assertThat(citation.policyVersion()).isEqualTo("C-2025"));
        List<PolicyCitationDto> c2026 = retriever.retrieve("退货期限 多少天", "SHOP_C",
                LocalDate.of(2026, 9, 2), PolicyRetriever.Mode.HYBRID, 5);
        assertThat(c2026).isNotEmpty().allSatisfy(citation ->
                assertThat(citation.policyVersion()).isEqualTo("C-2026Q4"));

        List<PolicyCitationDto> b2025 = retriever.retrieve("退货期限 多少天", "SHOP_B",
                LocalDate.of(2026, 7, 1), PolicyRetriever.Mode.HYBRID, 5);
        assertThat(b2025).isNotEmpty().allSatisfy(citation ->
                assertThat(citation.policyVersion()).isEqualTo("B-2026H2"));
        assertThat(retriever.retrieve("退货期限 多少天", "SHOP_B",
                LocalDate.of(2026, 6, 30), PolicyRetriever.Mode.HYBRID, 5))
                .isNotEmpty().allSatisfy(citation ->
                        assertThat(citation.policyVersion()).isEqualTo("B-2025"));

        assertThat(retriever.retrieve("退货期限 多少天", "SHOP_A",
                LocalDate.of(2024, 12, 31), PolicyRetriever.Mode.HYBRID, 5)).isEmpty();
        assertThat(retriever.retrieve("退货期限 多少天", "SHOP_A",
                LocalDate.of(2026, 12, 1), PolicyRetriever.Mode.HYBRID, 2)).hasSizeLessThanOrEqualTo(2);
    }

    @Test
    void keywordVectorAndHybridModesReturnCitedClauses() {
        ingestService.ingest();
        LocalDate orderDate = LocalDate.of(2026, 12, 1);

        List<PolicyCitationDto> keyword = retriever.retrieve("拆封 化妆品 还能退吗", "SHOP_C", orderDate,
                PolicyRetriever.Mode.KEYWORD, 3);
        assertThat(keyword).isNotEmpty();
        assertThat(keyword.get(0).clauseId()).isEqualTo("C-2026Q4-OPEN-01");
        assertThat(keyword.get(0).title()).contains("拆封");
        assertThat(keyword.get(0).contentSnippet()).contains("化妆品");
        assertThat(keyword).allSatisfy(citation ->
                assertThat(citation.retrievalMode()).isEqualTo("keyword"));
        assertThat(keyword).extracting(PolicyCitationDto::score)
                .isSortedAccordingTo(Comparator.reverseOrder());

        List<PolicyCitationDto> vector = retriever.retrieve("拆封的化妆品还能退吗", "SHOP_C", orderDate,
                PolicyRetriever.Mode.VECTOR, 3);
        assertThat(vector).extracting(PolicyCitationDto::clauseId).contains("C-2026Q4-OPEN-01");
        assertThat(vector).allSatisfy(citation ->
                assertThat(citation.retrievalMode()).isEqualTo("vector"));

        List<PolicyCitationDto> hybrid = retriever.retrieve("拆封的化妆品还能退吗", "SHOP_C", orderDate,
                PolicyRetriever.Mode.HYBRID, 3);
        assertThat(hybrid.get(0).clauseId()).isEqualTo("C-2026Q4-OPEN-01");
        assertThat(hybrid).allSatisfy(citation -> {
            assertThat(citation.retrievalMode()).isEqualTo("hybrid");
            assertThat(citation.policyVersion()).isEqualTo("C-2026Q4");
        });
        assertThat(hybrid).extracting(PolicyCitationDto::score)
                .isSortedAccordingTo(Comparator.reverseOrder());

        List<PolicyCitationDto> vip = retriever.retrieve("VIP 会员 退货期限 延长 多少天", "SHOP_A", orderDate,
                PolicyRetriever.Mode.KEYWORD, 3);
        assertThat(vip.get(0).clauseId()).isEqualTo("A-2026Q4-WIN-01");
    }

    @Test
    void concurrentIngestIsIdempotentWithoutDuplicateKeyError() throws Exception {
        int workers = 4;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<PolicyIngestService.IngestReport>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                // Separate instances exercise SQL-level ON CONFLICT concurrency in addition to singleton locking
                PolicyIngestService service = (i == 0)
                        ? ingestService
                        : new PolicyIngestService(jdbc, embeddingClient, ragProperties);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                    return service.ingest();
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<PolicyIngestService.IngestReport> future : futures) {
                PolicyIngestService.IngestReport report = future.get(30, TimeUnit.SECONDS);
                assertThat(report.total()).isEqualTo(42);
            }
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM policy_chunks", Integer.class)).isEqualTo(42);
    }
}
