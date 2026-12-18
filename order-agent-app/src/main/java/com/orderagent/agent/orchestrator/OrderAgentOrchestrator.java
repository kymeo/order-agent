package com.orderagent.agent.orchestrator;

import com.orderagent.agent.config.AgentProperties;
import com.orderagent.agent.gateway.McpToolResult;
import com.orderagent.agent.gateway.OrderToolGateway;
import com.orderagent.agent.llm.AgentLlmClient;
import com.orderagent.agent.thread.GraphCheckpointRepository;
import com.orderagent.agent.thread.ThreadEventRepository;
import com.orderagent.agent.thread.ThreadNotFoundException;
import com.orderagent.agent.thread.ThreadState;
import com.orderagent.agent.web.AgentChatRequest;
import com.orderagent.common.dto.AgentStreamEvent;
import com.orderagent.common.security.PiiSanitizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

@Service
public class OrderAgentOrchestrator implements AgentOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(OrderAgentOrchestrator.class);

    private final OrderAgentWorkflow workflow;
    private final ReactAgentRunner reactRunner;
    private final OrderToolGateway gateway;
    private final GraphCheckpointRepository checkpoints;
    private final ThreadEventRepository events;
    private final AgentRunRegistry registry;
    private final AgentProperties properties;
    private final AgentLlmClient llm;

    public OrderAgentOrchestrator(OrderAgentWorkflow workflow, ReactAgentRunner reactRunner,
                                  OrderToolGateway gateway, GraphCheckpointRepository checkpoints,
                                  ThreadEventRepository events, AgentRunRegistry registry,
                                  AgentProperties properties, AgentLlmClient llm) {
        this.workflow = workflow;
        this.reactRunner = reactRunner;
        this.gateway = gateway;
        this.checkpoints = checkpoints;
        this.events = events;
        this.registry = registry;
        this.properties = properties;
        this.llm = llm;
    }

    @Override
    public AgentRunResult runSync(AgentChatRequest request) {
        validate(request);
        List<AgentStreamEvent> collected = new CopyOnWriteArrayList<>();
        AgentRunContext context = newContext(request, collected::add, null, null, false);
        return executeRun(context, collected, true);
    }

    @Override
    public Flux<AgentStreamEvent> stream(AgentChatRequest request) {
        validate(request);
        Sinks.Many<AgentStreamEvent> sink = Sinks.many().unicast().onBackpressureBuffer();
        AgentRunContext context = newContext(request, sink::tryEmitNext, null, null, false);
        registry.register(context.threadId(), context);
        Schedulers.boundedElastic().schedule(() -> {
            try {
                executeRun(context, new CopyOnWriteArrayList<>(), true);
            } catch (RuntimeException error) {
                log.error("Streaming run failed for thread {}: {}", context.threadId(), error.getMessage(), error);
            } finally {
                registry.unregister(context.threadId(), context);
                sink.tryEmitComplete();
            }
        });
        return sink.asFlux().doOnCancel(context::cancel);
    }

    @Override
    public AgentRunResult resume(String threadId, String approvalId, Long approvedAmountCents) {
        ThreadState state = checkpoints.find(threadId)
                .orElseThrow(() -> new ThreadNotFoundException("Unknown thread: " + threadId));
        String message = String.valueOf(state.data().getOrDefault("message", ""));
        String mode = persistedMode(state);
        AgentChatRequest request = new AgentChatRequest(threadId, state.ticketId(), state.userId(),
                state.orderId(), message, mode);
        List<AgentStreamEvent> collected = new CopyOnWriteArrayList<>();
        AgentRunContext context = newContext(request, collected::add, approvalId, approvedAmountCents, true);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("approval_id", approvalId);
        if (approvedAmountCents != null) {
            meta.put("approved_amount_cents", approvedAmountCents);
        }
        context.emit("resumed", "approval", "主管审批已通过，继续处理退款", meta);
        return executeRun(context, collected, false);
    }

    @Override
    public AgentRunResult resumeRejected(String threadId, String approvalId, String comment) {
        ThreadState state = checkpoints.find(threadId)
                .orElseThrow(() -> new ThreadNotFoundException("Unknown thread: " + threadId));
        String mode = persistedMode(state);
        AgentChatRequest request = new AgentChatRequest(threadId, state.ticketId(), state.userId(),
                state.orderId(), String.valueOf(state.data().getOrDefault("message", "")), mode);
        List<AgentStreamEvent> collected = new CopyOnWriteArrayList<>();
        AgentRunContext context = newContext(request, collected::add, approvalId, null, true);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("approval_id", approvalId);
        context.emit("resumed", "approval", "主管已拒绝退款申请，正在回滚预占", meta);

        if (state.orderId() != null && !state.orderId().isBlank()) {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("ticket_id", state.ticketId());
            args.put("order_id", state.orderId());
            args.put("approval_id", approvalId);
            context.emit("tool_call", "reject", null,
                    Map.of("name", "cancel_refund_reservation", "args", args));
            McpToolResult cancel = gateway.cancelRefundReservation(state.ticketId(), state.orderId(), approvalId);
            Map<String, Object> resultMeta = new LinkedHashMap<>();
            resultMeta.put("name", "cancel_refund_reservation");
            resultMeta.put("ok", cancel.ok());
            resultMeta.put("decision", cancel.decision());
            context.emit("tool_result", "reject", cancel.message(), resultMeta);
        }

        String status = "REJECTED";
        String finalAnswer = "主管已拒绝本次退款申请"
                + (comment == null || comment.isBlank() ? "" : "（意见：" + PiiSanitizer.mask(comment) + "）")
                + "，预占已回滚，订单恢复原状态，未发生退款。";
        context.emit("final", "approval", finalAnswer, Map.of("status", status));
        context.emit("metrics", "approval", null, context.metricsMap());
        Map<String, Object> persisted = new LinkedHashMap<>(state.data());
        persisted.put("mode", mode);
        persisted.put("finalAnswer", finalAnswer);
        persisted.put("status", status);
        persisted.put("approvalId", approvalId);
        checkpoints.save(new ThreadState(threadId, state.ticketId(), state.userId(), state.orderId(),
                state.shopId(), status, approvalId, persisted, state.createdAt(), null));
        return new AgentRunResult(threadId, status, finalAnswer, List.copyOf(collected), context.metricsMap());
    }

    @Override
    public ThreadState cancelThread(String threadId) {
        ThreadState state = checkpoints.find(threadId)
                .orElseThrow(() -> new ThreadNotFoundException("Unknown thread: " + threadId));
        boolean activeCancelled = registry.cancel(threadId);
        if (!"WAITING_APPROVAL".equals(state.status())) {
            return state;
        }
        boolean rolledBack = false;
        if (state.orderId() != null && !state.orderId().isBlank()
                && state.approvalId() != null && !state.approvalId().isBlank()) {
            McpToolResult cancel = gateway.cancelRefundReservation(state.ticketId(), state.orderId(),
                    state.approvalId());
            rolledBack = cancel.ok();
        }
        String mode = persistedMode(state);
        AgentChatRequest request = new AgentChatRequest(threadId, state.ticketId(), state.userId(),
                state.orderId(), String.valueOf(state.data().getOrDefault("message", "")), mode);
        AgentRunContext context = newContext(request, event -> { }, state.approvalId(), null, true);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("approval_id", state.approvalId());
        meta.put("order_id", state.orderId());
        meta.put("reservation_cancelled", rolledBack);
        meta.put("active_run_cancelled", activeCancelled);
        context.emit("cancelled", "cancel", "已取消审批并回滚预占", meta);
        Map<String, Object> persisted = new LinkedHashMap<>(state.data());
        persisted.put("mode", mode);
        persisted.put("status", "CANCELLED");
        ThreadState updated = new ThreadState(threadId, state.ticketId(), state.userId(), state.orderId(),
                state.shopId(), "CANCELLED", state.approvalId(), persisted, state.createdAt(), null);
        checkpoints.save(updated);
        return checkpoints.find(threadId).orElse(updated);
    }

    @Override
    public List<AgentStreamEvent> events(String threadId) {
        return events.list(threadId);
    }

    @Override
    public Optional<ThreadState> thread(String threadId) {
        return checkpoints.find(threadId);
    }

    private AgentRunResult executeRun(AgentRunContext context, List<AgentStreamEvent> collected,
                                      boolean emitThreadEvent) {
        String status = "RUNNING";
        String finalAnswer = "";
        try {
            Map<String, Object> initial = new LinkedHashMap<>();
            initial.put("mode", context.mode());
            initial.put("message", PiiSanitizer.mask(context.message()));
            checkpoints.save(new ThreadState(context.threadId(), context.ticketId(), context.userId(),
                    context.orderId(), null, "RUNNING", context.approvalId(), initial, null, null));
            if (emitThreadEvent) {
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("ticketId", context.ticketId());
                meta.put("userId", context.userId());
                meta.put("orderId", context.orderId() == null ? "" : context.orderId());
                meta.put("mode", context.mode());
                context.emit("thread", "orchestrator", context.message(), meta);
            }
            registry.register(context.threadId(), context);
            Map<String, Object> finalState = "react".equals(context.mode())
                    ? reactRunner.run(context)
                    : workflow.run(context);
            status = String.valueOf(finalState.getOrDefault("status",
                    context.isCancelled() ? "CANCELLED" : "COMPLETED"));
            finalAnswer = String.valueOf(finalState.getOrDefault("finalAnswer", ""));
        } catch (RuntimeException error) {
            log.error("Agent run failed for thread {}: {}", context.threadId(), error.getMessage(), error);
            status = "FAILED";
            finalAnswer = "处理失败：" + error.getMessage();
            context.emit("error", "orchestrator", finalAnswer, Map.of("status", status));
            Map<String, Object> persisted = new LinkedHashMap<>();
            persisted.put("mode", context.mode());
            persisted.put("message", PiiSanitizer.mask(context.message()));
            persisted.put("finalAnswer", finalAnswer);
            persisted.put("status", status);
            checkpoints.save(new ThreadState(context.threadId(), context.ticketId(), context.userId(),
                    context.orderId(), null, status, context.approvalId(), persisted, null, null));
        } finally {
            registry.unregister(context.threadId(), context);
        }
        return new AgentRunResult(context.threadId(), status, finalAnswer, List.copyOf(collected),
                context.metricsMap());
    }

    private AgentRunContext newContext(AgentChatRequest request, Consumer<AgentStreamEvent> sink,
                                       String approvalId, Long approvalAmountCents, boolean resume) {
        String threadId = request.threadId();
        if (threadId == null || threadId.isBlank()) {
            threadId = "th-" + shortId();
        }
        String ticketId = request.ticketId();
        if (ticketId == null || ticketId.isBlank()) {
            ticketId = "TK-" + shortId().toUpperCase(Locale.ROOT);
        }
        String mode = request.mode() == null || request.mode().isBlank()
                ? "graph" : request.mode().trim().toLowerCase(Locale.ROOT);
        return new AgentRunContext(threadId, ticketId, request.userId().trim(),
                request.orderId() == null || request.orderId().isBlank() ? null : request.orderId().trim(),
                "tr-" + shortId(), request.message(), mode, approvalId, approvalAmountCents, resume,
                sink, events, properties.getLlm().getMaxSteps(), properties.getLlm().getMaxTokensPerThread());
    }

    private void validate(AgentChatRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request body is required");
        }
        if (request.userId() == null || request.userId().isBlank()) {
            throw new IllegalArgumentException("userId is required");
        }
        if (request.message() == null || request.message().isBlank()) {
            throw new IllegalArgumentException("message is required");
        }
        if (request.mode() != null && !request.mode().isBlank()) {
            String mode = request.mode().trim().toLowerCase(Locale.ROOT);
            if (!"graph".equals(mode) && !"react".equals(mode)) {
                throw new IllegalArgumentException("mode must be graph or react");
            }
        }
    }

    private String persistedMode(ThreadState state) {
        Object value = state.data().get("mode");
        if (value != null) {
            String normalized = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
            if ("graph".equals(normalized) || "react".equals(normalized)) {
                return normalized;
            }
        }
        return "graph";
    }

    private String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
