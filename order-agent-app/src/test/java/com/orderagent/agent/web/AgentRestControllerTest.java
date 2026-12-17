package com.orderagent.agent.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orderagent.agent.approval.ApprovalService;
import com.orderagent.agent.rag.PolicyIngestService;
import com.orderagent.agent.support.BizSchemaFixture;
import com.orderagent.agent.support.FakeGatewayConfig;
import com.orderagent.agent.support.FakeOrderToolGateway;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:5432/order_agent_test",
        "spring.flyway.clean-disabled=false",
        "spring.ai.mcp.client.enabled=false",
        "order-agent.llm.mode=offline-rule",
        "order-agent.rag.embedding.provider=hash"
})
@Import(FakeGatewayConfig.class)
class AgentRestControllerTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private FakeOrderToolGateway gateway;

    @Autowired
    private PolicyIngestService ingestService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Flyway flyway;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void resetDatabase() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).contains("test");
        flyway.clean();
        flyway.migrate();
        BizSchemaFixture.ensureApprovalTasks(jdbc);
        ingestService.ingest();
        gateway.reset();
    }

    @AfterEach
    void dropFixtureTable() {
        BizSchemaFixture.dropApprovalTasks(jdbc);
    }

    @Test
    void chatStreamEmitsContractEventsAndThreadsEndpointReturnsState() throws Exception {
        String body = "{\"ticketId\":\"TK-A-001\",\"userId\":\"USR-2001\",\"orderId\":\"ORD-A-001\","
                + "\"message\":\"申请退款 50 元，尺码不合适\",\"mode\":\"graph\"}";
        ResponseEntity<String> response = postRaw("/api/chat/stream", body);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).contains("text/event-stream");
        List<Map<String, Object>> events = parseSse(response.getBody());
        List<String> types = events.stream().map(event -> String.valueOf(event.get("type"))).toList();
        assertThat(types).contains("thread", "node", "citation", "guard", "tool_call", "tool_result",
                "token", "final", "metrics");
        Map<String, Object> finalEvent = events.stream().filter(e -> "final".equals(e.get("type"))).findFirst()
                .orElseThrow();
        String threadId = String.valueOf(finalEvent.get("threadId"));
        assertThat(threadId).isNotBlank();
        assertThat(String.valueOf(finalEvent.get("content"))).contains("50.00");
        assertThat(gateway.submittedRefunds).hasSize(1);

        ResponseEntity<Map> thread = restTemplate.getForEntity("/api/threads/" + threadId, Map.class);
        assertThat(thread.getStatusCode().value()).isEqualTo(200);
        assertThat(thread.getBody().get("status")).isEqualTo("COMPLETED");
        assertThat(thread.getBody().get("orderId")).isEqualTo("ORD-A-001");

        ResponseEntity<String> replay = restTemplate.getForEntity("/api/threads/" + threadId + "/events", String.class);
        assertThat(replay.getStatusCode().value()).isEqualTo(200);
        assertThat(parseSse(replay.getBody())).extracting(e -> String.valueOf(e.get("type")))
                .contains("final", "metrics");

        assertThat(restTemplate.getForEntity("/api/threads/th-missing", Map.class).getStatusCode().value())
                .isEqualTo(404);
    }

    @Test
    void agentRunAndApprovalEndpointsApproveModifyConflictAndReject() throws Exception {
        Map<String, Object> run = postJsonMap("/api/agent/run",
                "{\"ticketId\":\"TK-A-004\",\"userId\":\"USR-2004\",\"orderId\":\"ORD-A-004\","
                        + "\"message\":\"申请退款 300 元，质量问题\",\"mode\":\"graph\"}");
        assertThat(run.get("status")).isEqualTo("WAITING_APPROVAL");
        String threadId = String.valueOf(run.get("threadId"));
        String approvalId = extractApprovalId(run);
        assertThat(approvalId).startsWith("AP-");
        assertThat(run.get("events")).isInstanceOf(List.class);

        ResponseEntity<List> pending = restTemplate.getForEntity("/api/approvals?status=PENDING", List.class);
        assertThat(pending.getStatusCode().value()).isEqualTo(200);
        assertThat(pending.getBody()).extracting(item -> ((Map<?, ?>) item).get("approvalId"))
                .contains(approvalId);

        ResponseEntity<Map> approve = postMap("/api/approvals/" + approvalId + "/decision",
                "{\"decision\":\"APPROVE\",\"supervisorId\":\"SUP-01\",\"comment\":\"同意\"}");
        assertThat(approve.getStatusCode().value()).isEqualTo(200);
        assertThat(((Map<?, ?>) approve.getBody().get("approval")).get("status")).isEqualTo("APPROVED");
        assertThat(approve.getBody().get("threadStatus")).isEqualTo("COMPLETED");
        assertThat(gateway.submittedRefunds).hasSize(1);

        ResponseEntity<Map> duplicate = postMap("/api/approvals/" + approvalId + "/decision",
                "{\"decision\":\"APPROVE\",\"supervisorId\":\"SUP-02\",\"comment\":\"again\"}");
        assertThat(duplicate.getStatusCode().value()).isEqualTo(409);
        assertThat(((Map<?, ?>) duplicate.getBody().get("approval")).get("status")).isEqualTo("APPROVED");
        assertThat(gateway.submittedRefunds).hasSize(1);

        ResponseEntity<Map> thread = restTemplate.getForEntity("/api/threads/" + threadId, Map.class);
        assertThat(thread.getBody().get("status")).isEqualTo("COMPLETED");

        // Second HITL thread rejected: reservation cancelled, approval rejected.
        Map<String, Object> run2 = postJsonMap("/api/agent/run",
                "{\"ticketId\":\"TK-A-004\",\"userId\":\"USR-2004\",\"orderId\":\"ORD-A-004\","
                        + "\"message\":\"申请退款 300 元，质量问题\",\"mode\":\"graph\"}");
        String approvalId2 = extractApprovalId(run2);
        ResponseEntity<Map> reject = postMap("/api/approvals/" + approvalId2 + "/decision",
                "{\"decision\":\"REJECT\",\"supervisorId\":\"SUP-03\",\"comment\":\"不符合\"}");
        assertThat(reject.getStatusCode().value()).isEqualTo(200);
        assertThat(((Map<?, ?>) reject.getBody().get("approval")).get("status")).isEqualTo("REJECTED");
        assertThat(gateway.cancelledReservations).hasSize(1);
        assertThat(gateway.submittedRefunds).hasSize(1);

        assertThat(postMap("/api/approvals/AP-NOPE/decision",
                "{\"decision\":\"APPROVE\",\"supervisorId\":\"SUP-01\"}").getStatusCode().value())
                .isEqualTo(404);
        assertThat(postMap("/api/approvals/" + approvalId + "/decision",
                "{\"decision\":\"BOGUS\",\"supervisorId\":\"SUP-01\"}").getStatusCode().value())
                .isEqualTo(400);
    }

    @Test
    void cancelEndpointAndConfigEndpoint() throws Exception {
        Map<String, Object> run = postJsonMap("/api/agent/run",
                "{\"ticketId\":\"TK-A-004\",\"userId\":\"USR-2004\",\"orderId\":\"ORD-A-004\","
                        + "\"message\":\"申请退款 300 元，质量问题\",\"mode\":\"graph\"}");
        String threadId = String.valueOf(run.get("threadId"));

        ResponseEntity<Map> cancelled = postMap("/api/threads/" + threadId + "/cancel", "");
        assertThat(cancelled.getStatusCode().value()).isEqualTo(200);
        assertThat(cancelled.getBody().get("status")).isEqualTo("CANCELLED");
        assertThat(gateway.cancelledReservations).hasSize(1);

        ResponseEntity<Map> config = restTemplate.getForEntity("/api/config", Map.class);
        assertThat(config.getStatusCode().value()).isEqualTo(200);
        assertThat(config.getBody().get("llmMode")).isEqualTo("offline-rule");
        assertThat(config.getBody().get("mcpAdminBaseUrl")).isNotNull();
        assertThat(config.getBody().get("model")).isNotNull();

        ResponseEntity<String> badRequest = postRaw("/api/chat/stream",
                "{\"userId\":\"USR-2001\",\"orderId\":\"ORD-A-001\"}");
        assertThat(badRequest.getStatusCode().value()).isEqualTo(400);
    }

    private ResponseEntity<String> postRaw(String path, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_JSON));
        return restTemplate.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }

    private Map<String, Object> postJsonMap(String path, String body) throws Exception {
        ResponseEntity<String> raw = postRaw(path, body);
        assertThat(raw.getStatusCode().value()).isEqualTo(200);
        return objectMapper.readValue(raw.getBody(), Map.class);
    }

    private ResponseEntity<Map> postMap(String path, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
    }

    private List<Map<String, Object>> parseSse(String body) throws Exception {
        List<Map<String, Object>> events = new ArrayList<>();
        for (String line : body.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("data:")) {
                String payload = trimmed.substring("data:".length()).trim();
                if (!payload.isEmpty()) {
                    events.add(objectMapper.readValue(payload, Map.class));
                }
            }
        }
        return events;
    }

    private String extractApprovalId(Map<String, Object> run) {
        List<Map<String, Object>> events = (List<Map<String, Object>>) run.get("events");
        return events.stream().filter(event -> "interrupt".equals(event.get("type"))).findFirst()
                .map(event -> String.valueOf(((Map<?, ?>) event.get("metadata")).get("approval_id")))
                .orElseThrow(() -> new AssertionError("No interrupt event: " + events));
    }
}
