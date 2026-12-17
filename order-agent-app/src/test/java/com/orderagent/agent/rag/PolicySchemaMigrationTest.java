package com.orderagent.agent.rag;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:5432/order_agent_test",
        "spring.flyway.clean-disabled=false",
        "spring.ai.mcp.client.enabled=false",
        "order-agent.rag.embedding.provider=hash"
})
class PolicySchemaMigrationTest {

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
    void migrationInstallsPgvectorAndPolicyChunksContract() {
        assertThat(jdbc.queryForObject("SELECT extname FROM pg_extension WHERE extname = 'vector'", String.class))
                .isEqualTo("vector");
        assertThat(jdbc.queryForObject(
                "SELECT format_type(atttypid, atttypmod) FROM pg_attribute "
                        + "WHERE attrelid = 'policy_chunks'::regclass AND attname = 'embedding'", String.class))
                .isEqualTo("vector(1536)");
        assertThat(jdbc.queryForObject(
                "SELECT format_type(atttypid, atttypmod) FROM pg_attribute "
                        + "WHERE attrelid = 'policy_chunks'::regclass AND attname = 'tsv'", String.class))
                .isEqualTo("tsvector");

        List<String> columns = jdbc.queryForList(
                "SELECT column_name FROM information_schema.columns WHERE table_name = 'policy_chunks'", String.class);
        assertThat(columns).contains("chunk_id", "clause_id", "shop_id", "policy_version", "effective_date",
                "expiry_date", "title", "content", "content_hash", "is_table", "embedding", "tsv");

        List<String> uniqueColumns = jdbc.queryForList(
                "SELECT a.attname FROM pg_index i "
                        + "JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY(i.indkey) "
                        + "WHERE i.indrelid = 'policy_chunks'::regclass AND i.indisunique "
                        + "AND i.indpred IS NULL ORDER BY a.attname", String.class);
        assertThat(uniqueColumns).contains("clause_id", "policy_version", "shop_id");

        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM information_schema.tables WHERE table_name = 'policy_chunks'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM information_schema.tables WHERE table_name = 'flyway_history_agent'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void identityKeyRejectsDuplicateShopClauseVersion() {
        String insert = "INSERT INTO policy_chunks (chunk_id, clause_id, shop_id, policy_version, effective_date, "
                + "expiry_date, title, content, content_hash, is_table, embedding, tsv) "
                + "VALUES (?, 'WIN-01', 'SHOP_A', 'A-2025', '2025-01-01', '2026-10-01', 't', 'c', 'h', false, "
                + "CAST(? AS vector), to_tsvector('simple', '退货'))";
        String vector = vectorLiteral(1536);
        jdbc.update(insert, "chunk-1", vector);
        assertThatThrownBy(() -> jdbc.update(insert, "chunk-2", vector))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private String vectorLiteral(int dim) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < dim; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(i == 0 ? "1" : "0");
        }
        return sb.append(']').toString();
    }
}
