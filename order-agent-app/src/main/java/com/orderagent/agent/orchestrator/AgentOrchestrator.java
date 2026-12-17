package com.orderagent.agent.orchestrator;

import com.orderagent.agent.thread.ThreadState;
import com.orderagent.agent.web.AgentChatRequest;
import com.orderagent.common.dto.AgentStreamEvent;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Optional;

public interface AgentOrchestrator {

    AgentRunResult runSync(AgentChatRequest request);

    Flux<AgentStreamEvent> stream(AgentChatRequest request);

    AgentRunResult resume(String threadId, String approvalId, Long approvedAmountCents);

    AgentRunResult resumeRejected(String threadId, String approvalId, String comment);

    ThreadState cancelThread(String threadId);

    List<AgentStreamEvent> events(String threadId);

    Optional<ThreadState> thread(String threadId);
}
