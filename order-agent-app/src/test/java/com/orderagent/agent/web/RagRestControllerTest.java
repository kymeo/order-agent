package com.orderagent.agent.web;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:5432/order_agent_test",
        "spring.flyway.clean-disabled=false",
        "spring.ai.mcp.client.enabled=false",
        "order-agent.rag.embedding.provider=hash"
})
class RagRestControllerTest {

    @Autowired
    private TestRestTemplate restTemplate;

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
    void ingestEndpointIsIncrementalAndSearchEndpointReturnsCitations() {
        ResponseEntity<Map> firstIngest = restTemplate.postForEntity("/api/rag/ingest", null, Map.class);
        assertThat(firstIngest.getStatusCode().value()).isEqualTo(200);
        assertThat(((Number) firstIngest.getBody().get("total")).intValue()).isEqualTo(42);
        assertThat(((Number) firstIngest.getBody().get("inserted")).intValue()).isEqualTo(42);
        assertThat(((Number) firstIngest.getBody().get("skipped")).intValue()).isZero();

        ResponseEntity<Map> secondIngest = restTemplate.postForEntity("/api/rag/ingest", null, Map.class);
        assertThat(((Number) secondIngest.getBody().get("inserted")).intValue()).isZero();
        assertThat(((Number) secondIngest.getBody().get("skipped")).intValue()).isEqualTo(42);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"query\":\"拆封 化妆品 还能退吗\",\"shopId\":\"SHOP_C\","
                + "\"orderDate\":\"2026-12-01\",\"mode\":\"hybrid\",\"topK\":3}";
        ResponseEntity<List> search = restTemplate.exchange(
                "/api/rag/search", HttpMethod.POST, new HttpEntity<>(body, headers), List.class);
        assertThat(search.getStatusCode().value()).isEqualTo(200);
        List<Map<String, Object>> citations = search.getBody();
        assertThat(citations).isNotEmpty().hasSizeLessThanOrEqualTo(3);
        Map<String, Object> top = citations.get(0);
        assertThat(top.get("clauseId")).isEqualTo("C-2026Q4-OPEN-01");
        assertThat(top.get("shopId")).isEqualTo("SHOP_C");
        assertThat(top.get("policyVersion")).isEqualTo("C-2026Q4");
        assertThat(top.get("effectiveDate")).isEqualTo("2026-09-01");
        assertThat(String.valueOf(top.get("title"))).contains("拆封");
        assertThat(String.valueOf(top.get("contentSnippet"))).contains("化妆品");
        assertThat(top.get("retrievalMode")).isEqualTo("hybrid");
        assertThat(((Number) top.get("score")).doubleValue()).isPositive();

        String keywordBody = "{\"query\":\"拆封 化妆品 还能退吗\",\"shopId\":\"SHOP_C\","
                + "\"orderDate\":\"2026-12-01\",\"mode\":\"keyword\"}";
        ResponseEntity<List> keyword = restTemplate.exchange(
                "/api/rag/search", HttpMethod.POST, new HttpEntity<>(keywordBody, headers), List.class);
        assertThat(keyword.getStatusCode().value()).isEqualTo(200);
        assertThat(((Map<String, Object>) keyword.getBody().get(0)).get("retrievalMode")).isEqualTo("keyword");

        ResponseEntity<Map> badMode = restTemplate.exchange(
                "/api/rag/search", HttpMethod.POST,
                new HttpEntity<>("{\"query\":\"退货\",\"shopId\":\"SHOP_C\",\"orderDate\":\"2026-12-01\","
                        + "\"mode\":\"bogus\"}", headers), Map.class);
        assertThat(badMode.getStatusCode().value()).isEqualTo(400);

        ResponseEntity<Map> missingQuery = restTemplate.exchange(
                "/api/rag/search", HttpMethod.POST,
                new HttpEntity<>("{\"shopId\":\"SHOP_C\",\"orderDate\":\"2026-12-01\"}", headers), Map.class);
        assertThat(missingQuery.getStatusCode().value()).isEqualTo(400);

        ResponseEntity<Map> badDate = restTemplate.exchange(
                "/api/rag/search", HttpMethod.POST,
                new HttpEntity<>("{\"query\":\"退货\",\"shopId\":\"SHOP_C\",\"orderDate\":\"12/01/2026\"}",
                        headers), Map.class);
        assertThat(badDate.getStatusCode().value()).isEqualTo(400);
    }
}
