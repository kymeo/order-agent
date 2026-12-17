package com.orderagent.mcp.web;

import com.orderagent.mcp.config.OrderMcpProperties;
import com.orderagent.mcp.gateway.ToolResponse;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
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
        "order-mcp.callback.scheduler-enabled=false"
})
class OrderRestControllerTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Flyway flyway;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private OrderMcpProperties properties;

    @BeforeEach
    void resetDatabase() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).contains("test");
        flyway.clean();
        flyway.migrate();
        redis.delete(properties.getCallback().getStreamKey());
    }

    @Test
    void postRefundsUsesTheSameGatewayPathWithCorsAndReplay() {
        String body = "{\"ticket_id\":\"TK-A-001\",\"order_id\":\"ORD-A-001\",\"amount_cents\":5000,"
                + "\"reason\":\"尺码不合适\"}";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setOrigin("http://localhost:8080");

        ResponseEntity<ToolResponse> first = restTemplate.exchange(
                "/api/refunds", HttpMethod.POST, new HttpEntity<>(body, headers), ToolResponse.class);
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(first.getHeaders().getAccessControlAllowOrigin()).isEqualTo("http://localhost:8080");
        assertThat(first.getBody()).isNotNull();
        assertThat(first.getBody().ok()).isTrue();
        assertThat(first.getBody().decision()).isEqualTo("AUTO_APPROVE_FAST");
        assertThat(first.getBody().operationId()).hasSize(64);
        assertThat(first.getBody().replayed()).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_id = 'ORD-A-001'", String.class))
                .isEqualTo("REFUND_PENDING");

        ResponseEntity<ToolResponse> replay = restTemplate.exchange(
                "/api/refunds", HttpMethod.POST, new HttpEntity<>(body, headers), ToolResponse.class);
        assertThat(replay.getBody()).isNotNull();
        assertThat(replay.getBody().replayed()).isTrue();
        assertThat(replay.getBody().operationId()).isEqualTo(first.getBody().operationId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refund_records", Integer.class)).isEqualTo(1);

        // The demo UI origin is allowed; any other origin is rejected by the CORS filter without echoing headers.
        headers.setOrigin("http://evil.example.com");
        ResponseEntity<String> rejectedOrigin = restTemplate.exchange(
                "/api/refunds", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
        assertThat(rejectedOrigin.getStatusCode().value()).isEqualTo(403);
        assertThat(rejectedOrigin.getHeaders().getAccessControlAllowOrigin()).isNull();
    }

    @Test
    void adminListEndpointsReturnBoundedJsonLists() {
        String body = "{\"ticket_id\":\"TK-A-001\",\"order_id\":\"ORD-A-001\",\"amount_cents\":5000,\"reason\":\"x\"}";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        restTemplate.exchange("/api/refunds", HttpMethod.POST, new HttpEntity<>(body, headers), ToolResponse.class);

        assertThat(adminList("/api/admin/orders?limit=5")).hasSize(5);
        assertThat(adminList("/api/admin/orders?limit=1000")).hasSize(60);
        assertThat(adminList("/api/admin/refunds")).hasSize(1);
        assertThat(adminList("/api/admin/ledger")).hasSize(1);
        assertThat(adminList("/api/admin/transactions")).hasSize(1);
        assertThat(adminList("/api/admin/wallets")).hasSize(60);
        assertThat(adminList("/api/admin/approvals")).isEmpty();
        assertThat(adminList("/api/admin/dlq")).isEmpty();

        Map<String, Object> ledger = (Map<String, Object>) adminList("/api/admin/ledger").get(0);
        assertThat(ledger.get("action")).isEqualTo("submit_refund");
        assertThat(ledger.get("status")).isEqualTo("SUCCEEDED");
        assertThat(String.valueOf(ledger.get("response_json"))).contains("AUTO_FAST_UNDER_50_YUAN");
    }

    @Test
    void demoResetRestoresSeedAndClearsLedgerStream() {
        String body = "{\"ticket_id\":\"TK-A-001\",\"order_id\":\"ORD-A-001\",\"amount_cents\":5000,\"reason\":\"x\"}";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        restTemplate.exchange("/api/refunds", HttpMethod.POST, new HttpEntity<>(body, headers), ToolResponse.class);
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_id = 'ORD-A-001'", String.class))
                .isEqualTo("REFUND_PENDING");
        assertThat(redis.opsForStream().size(properties.getCallback().getStreamKey())).isPositive();

        ResponseEntity<Map> reset = restTemplate.postForEntity("/api/admin/demo/reset", null, Map.class);
        assertThat(reset.getStatusCode().value()).isEqualTo(200);
        assertThat(reset.getBody().get("reset")).isEqualTo(true);

        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_id = 'ORD-A-001'", String.class)).isEqualTo("DELIVERED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class)).isEqualTo(60);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refund_records", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tool_execution_ledger", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_transactions", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT paid_amount_cents FROM orders WHERE order_id = 'ORD-A-012'", Long.class)).isEqualTo(25000L);
        assertThat(redis.opsForStream().size(properties.getCallback().getStreamKey())).isZero();
    }

    private List<Map<String, Object>> adminList(String path) {
        ResponseEntity<List> response = restTemplate.getForEntity(path, List.class);
        assertThat(response.getStatusCode().value()).as(path).isEqualTo(200);
        return response.getBody();
    }
}
