package com.orderagent.agent.web;

import com.orderagent.agent.config.AgentProperties;
import com.orderagent.agent.llm.AgentLlmClient;
import com.orderagent.agent.orchestrator.AgentOrchestrator;
import com.orderagent.agent.orchestrator.AgentRunResult;
import com.orderagent.agent.thread.ThreadNotFoundException;
import com.orderagent.agent.thread.ThreadState;
import com.orderagent.common.dto.AgentStreamEvent;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class AgentRestController {

    private final AgentOrchestrator orchestrator;
    private final AgentProperties properties;
    private final AgentLlmClient llm;

    public AgentRestController(AgentOrchestrator orchestrator, AgentProperties properties, AgentLlmClient llm) {
        this.orchestrator = orchestrator;
        this.properties = properties;
        this.llm = llm;
    }

    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<?> chatStream(@RequestBody(required = false) AgentChatRequest request) {
        try {
            Flux<ServerSentEvent<AgentStreamEvent>> flux = orchestrator.stream(request)
                    .map(event -> ServerSentEvent.<AgentStreamEvent>builder(event).build());
            return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).body(flux);
        } catch (IllegalArgumentException error) {
            return badRequest(error.getMessage());
        }
    }

    @PostMapping(value = "/agent/run", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<?>> run(@RequestBody(required = false) AgentChatRequest request) {
        return Mono.fromCallable(() -> orchestrator.runSync(request))
                .subscribeOn(Schedulers.boundedElastic())
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .onErrorResume(IllegalArgumentException.class,
                        error -> Mono.just(badRequest(error.getMessage())));
    }

    @GetMapping(value = "/threads/{threadId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<?>> thread(@PathVariable String threadId) {
        return Mono.<ResponseEntity<?>>fromCallable(() -> orchestrator.thread(threadId)
                        .<ResponseEntity<?>>map(state -> ResponseEntity.ok(threadView(state)))
                        .orElseGet(() -> ResponseEntity.status(404).body(Map.of("error", "Thread not found"))))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping(value = "/threads/{threadId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Mono<ResponseEntity<?>> threadEvents(@PathVariable String threadId) {
        return Mono.<ResponseEntity<?>>fromCallable(() -> {
                    if (orchestrator.thread(threadId).isEmpty()) {
                        return ResponseEntity.status(404).contentType(MediaType.APPLICATION_JSON)
                                .body(Map.of("error", "Thread not found"));
                    }
                    Flux<ServerSentEvent<AgentStreamEvent>> flux = Flux.fromIterable(orchestrator.events(threadId))
                            .map(event -> ServerSentEvent.<AgentStreamEvent>builder(event).build());
                    return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).body(flux);
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    @PostMapping(value = "/threads/{threadId}/cancel", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<?>> cancel(@PathVariable String threadId) {
        return Mono.fromCallable(() -> orchestrator.cancelThread(threadId))
                .subscribeOn(Schedulers.boundedElastic())
                .<ResponseEntity<?>>map(state -> ResponseEntity.ok(threadView(state)))
                .onErrorResume(ThreadNotFoundException.class,
                        error -> Mono.just(ResponseEntity.status(404).body(Map.of("error", error.getMessage()))));
    }

    @GetMapping(value = "/config", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> config() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("mcpAdminBaseUrl", properties.getMcpAdminBaseUrl());
        config.put("llmMode", llm.mode());
        config.put("model", properties.getLlm().getModel());
        return config;
    }

    private Map<String, Object> threadView(ThreadState state) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("threadId", state.threadId());
        view.put("ticketId", state.ticketId());
        view.put("userId", state.userId());
        view.put("orderId", state.orderId());
        view.put("shopId", state.shopId());
        view.put("status", state.status());
        view.put("approvalId", state.approvalId());
        return view;
    }

    private ResponseEntity<Map<String, Object>> badRequest(String message) {
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body(Map.of("error", message));
    }
}
