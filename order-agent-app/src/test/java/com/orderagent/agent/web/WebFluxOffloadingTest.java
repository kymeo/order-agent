package com.orderagent.agent.web;

import com.orderagent.agent.approval.ApprovalService;
import com.orderagent.agent.config.AgentProperties;
import com.orderagent.agent.llm.AgentLlmClient;
import com.orderagent.agent.orchestrator.AgentOrchestrator;
import com.orderagent.agent.rag.PolicyIngestService;
import com.orderagent.agent.rag.PolicyRetriever;
import com.orderagent.agent.thread.ThreadState;
import com.orderagent.common.dto.AgentStreamEvent;
import com.orderagent.common.dto.ApprovalTaskDto;
import com.orderagent.common.dto.PolicyCitationDto;
import com.orderagent.common.state.ApprovalStatus;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WebFluxOffloadingTest {

    @Test
    void agentThreadOffloadsToBoundedElastic() {
        AgentOrchestrator orchestrator = mock(AgentOrchestrator.class);
        AgentLlmClient llm = mock(AgentLlmClient.class);
        AtomicReference<String> executionThread = new AtomicReference<>();
        ThreadState state = sampleThread("th-1");
        when(orchestrator.thread("th-1")).thenAnswer(inv -> {
            executionThread.set(Thread.currentThread().getName());
            return Optional.of(state);
        });

        WebTestClient client = WebTestClient.bindToController(
                new AgentRestController(orchestrator, new AgentProperties(), llm)).build();
        String callerThread = Thread.currentThread().getName();

        client.get().uri("/api/threads/th-1")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.threadId").isEqualTo("th-1")
                .jsonPath("$.status").isEqualTo("COMPLETED");

        assertThat(executionThread.get())
                .isNotNull()
                .isNotEqualTo(callerThread)
                .startsWith("boundedElastic-");
    }

    @Test
    void agentThreadEventsOffloadsToBoundedElastic() {
        AgentOrchestrator orchestrator = mock(AgentOrchestrator.class);
        AgentLlmClient llm = mock(AgentLlmClient.class);
        AtomicReference<String> threadLookupThread = new AtomicReference<>();
        AtomicReference<String> eventsLookupThread = new AtomicReference<>();
        ThreadState state = sampleThread("th-1");
        AgentStreamEvent event = AgentStreamEvent.of("final", "th-1", "tr-1", "finalize", "退款已完成", Map.of());
        when(orchestrator.thread("th-1")).thenAnswer(inv -> {
            threadLookupThread.set(Thread.currentThread().getName());
            return Optional.of(state);
        });
        when(orchestrator.events("th-1")).thenAnswer(inv -> {
            eventsLookupThread.set(Thread.currentThread().getName());
            return List.of(event);
        });

        WebTestClient client = WebTestClient.bindToController(
                new AgentRestController(orchestrator, new AgentProperties(), llm)).build();
        String callerThread = Thread.currentThread().getName();

        String body = client.get().uri("/api/threads/th-1/events")
                .accept(MediaType.TEXT_EVENT_STREAM)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();

        assertThat(body).contains("final");
        assertThat(threadLookupThread.get())
                .isNotNull()
                .isNotEqualTo(callerThread)
                .startsWith("boundedElastic-");
        assertThat(eventsLookupThread.get())
                .isNotNull()
                .isNotEqualTo(callerThread)
                .startsWith("boundedElastic-");
    }

    @Test
    void approvalListOffloadsToBoundedElastic() {
        ApprovalService approvalService = mock(ApprovalService.class);
        AtomicReference<String> executionThread = new AtomicReference<>();
        ApprovalTaskDto task = new ApprovalTaskDto("AP-1", "th-1", "TK-1", "ORD-A-004", "SHOP_A",
                30000L, null, "HITL_AMOUNT_EXCEEDS_200_YUAN", "质量问题",
                ApprovalStatus.PENDING, null, null, Instant.now(), null);
        when(approvalService.list("PENDING")).thenAnswer(inv -> {
            executionThread.set(Thread.currentThread().getName());
            return List.of(task);
        });

        WebTestClient client = WebTestClient.bindToController(new ApprovalController(approvalService)).build();
        String callerThread = Thread.currentThread().getName();

        client.get().uri("/api/approvals?status=PENDING")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].approvalId").isEqualTo("AP-1");

        assertThat(executionThread.get())
                .isNotNull()
                .isNotEqualTo(callerThread)
                .startsWith("boundedElastic-");
    }

    @Test
    void ragSearchOffloadsToBoundedElastic() {
        PolicyRetriever retriever = mock(PolicyRetriever.class);
        PolicyIngestService ingestService = mock(PolicyIngestService.class);
        AtomicReference<String> executionThread = new AtomicReference<>();
        PolicyCitationDto citation = new PolicyCitationDto("C-2026Q4-OPEN-01", "SHOP_C", "C-2026Q4",
                LocalDate.of(2026, 9, 1), "拆封退货规则", "化妆品拆封后不可退", 0.92, "hybrid");
        when(retriever.retrieve(anyString(), anyString(), any(LocalDate.class), any(PolicyRetriever.Mode.class),
                anyInt())).thenAnswer(inv -> {
            executionThread.set(Thread.currentThread().getName());
            return List.of(citation);
        });

        WebTestClient client = WebTestClient.bindToController(
                new RagRestController(retriever, ingestService)).build();
        String callerThread = Thread.currentThread().getName();

        client.post().uri("/api/rag/search")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"query\":\"拆封 化妆品\",\"shopId\":\"SHOP_C\",\"orderDate\":\"2026-12-01\","
                        + "\"mode\":\"hybrid\",\"topK\":3}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].clauseId").isEqualTo("C-2026Q4-OPEN-01");

        assertThat(executionThread.get())
                .isNotNull()
                .isNotEqualTo(callerThread)
                .startsWith("boundedElastic-");
    }

    @Test
    void ragIngestOffloadsToBoundedElastic() {
        PolicyRetriever retriever = mock(PolicyRetriever.class);
        PolicyIngestService ingestService = mock(PolicyIngestService.class);
        AtomicReference<String> executionThread = new AtomicReference<>();
        when(ingestService.ingest()).thenAnswer(inv -> {
            executionThread.set(Thread.currentThread().getName());
            return new PolicyIngestService.IngestReport(42, 42, 0, 0, 42, "hash");
        });

        WebTestClient client = WebTestClient.bindToController(
                new RagRestController(retriever, ingestService)).build();
        String callerThread = Thread.currentThread().getName();

        client.post().uri("/api/rag/ingest")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.total").isEqualTo(42);

        assertThat(executionThread.get())
                .isNotNull()
                .isNotEqualTo(callerThread)
                .startsWith("boundedElastic-");
    }

    @Test
    void envExampleAndApplicationYmlAlignOn1536AndMiniMaxDefaults() throws Exception {
        Path envExample = Files.exists(Path.of(".env.example"))
                ? Path.of(".env.example") : Path.of("../.env.example");
        assertThat(envExample).exists();
        String envContent = Files.readString(envExample, StandardCharsets.UTF_8);
        assertThat(envContent)
                .doesNotContain("EMBEDDING_DIMENSIONS=1024")
                .doesNotContain("text-embedding-v3")
                .contains("RAG_EMBEDDING_PROVIDER=auto")
                .contains("RAG_EMBEDDING_MODEL=embo-01")
                .contains("RAG_EMBEDDING_BASE_URL")
                .contains("RAG_EMBEDDING_API_KEY")
                .contains("1536");

        Path appYml = Files.exists(Path.of("src/main/resources/application.yml"))
                ? Path.of("src/main/resources/application.yml")
                : Path.of("order-agent-app/src/main/resources/application.yml");
        assertThat(appYml).exists();
        String ymlContent = Files.readString(appYml, StandardCharsets.UTF_8);
        assertThat(ymlContent)
                .contains("${RAG_EMBEDDING_BASE_URL:${LLM_BASE_URL:https://api.minimaxi.com}}")
                .contains("${RAG_EMBEDDING_API_KEY:${LLM_API_KEY:}}")
                .contains("MiniMax-M3.1-Flash")
                .doesNotContain("DeepSeek-Flash");

        assertThat(new AgentProperties().getLlm().getModel()).isEqualTo("MiniMax-M3.1-Flash");
    }

    private ThreadState sampleThread(String threadId) {
        return new ThreadState(threadId, "TK-A-001", "USR-2001", "ORD-A-001", "SHOP_A",
                "COMPLETED", null, Map.of(), Instant.now(), Instant.now());
    }
}
