package com.orderagent.agent.advisor;

import com.orderagent.agent.llm.AgentLlmClient;
import com.orderagent.agent.llm.OpenAiAgentLlmClient;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdvisorChainTest {

    @Test
    void piiMaskingAdvisorMasksPromptBeforeChatModelAndScrubsOutput() {
        ChatModel chatModel = mock(ChatModel.class);
        AtomicReference<String> capturedPrompt = new AtomicReference<>();
        when(chatModel.call(any(Prompt.class))).thenAnswer(inv -> {
            Prompt prompt = inv.getArgument(0);
            capturedPrompt.set(prompt.getContents());
            return jsonResponse(
                    "{\"intent\":\"REFUND\",\"amount_cents\":5000,"
                            + "\"reason\":\"回电 13912345678 密钥 sk-leaked99999999\","
                            + "\"policy_query\":\"退货\"}",
                    15, 10);
        });

        OpenAiAgentLlmClient client = new OpenAiAgentLlmClient(chatModel, "MiniMax-M3.1-Flash");
        LlmCallContext ctx = new LlmCallContext("th-pii", "tr-pii", 8, 20000);

        AgentLlmClient.Proposal proposal = client.analyze(
                "手机号 13800138000，密钥 sk-secret12345678，申请退款 50 元",
                "orderId=ORD-A-001, email=buyer@example.com",
                ctx);

        assertThat(capturedPrompt.get())
                .doesNotContain("13800138000")
                .doesNotContain("sk-secret12345678")
                .doesNotContain("buyer@example.com")
                .contains("138****8000")
                .contains("[REDACTED_SECRET]")
                .contains("b***@example.com");
        assertThat(proposal.reason())
                .doesNotContain("13912345678")
                .doesNotContain("sk-leaked99999999")
                .contains("139****5678")
                .contains("[REDACTED_SECRET]");
    }

    @Test
    void budgetAdvisorTripsOnMaxTokensPerThreadBeforeNextCall() {
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(jsonResponse(
                "{\"intent\":\"REFUND\",\"amount_cents\":5000,\"reason\":\"尺码不合适\",\"policy_query\":\"退货\"}",
                70, 50));

        OpenAiAgentLlmClient client = new OpenAiAgentLlmClient(chatModel, "MiniMax-M3.1-Flash");
        LlmCallContext ctx = new LlmCallContext("th-tokens", "tr-tokens", 8, 100);

        AgentLlmClient.Proposal first = client.analyze("申请退款 50 元", "orderId=ORD-A-001", ctx);
        assertThat(first.mode()).isEqualTo("real");
        assertThat(ctx.totalTokens()).isEqualTo(120);

        assertThatThrownBy(() -> client.analyze("再次确认退款", "orderId=ORD-A-001", ctx))
                .isInstanceOf(AgentBudgetExceededException.class)
                .hasMessageContaining("token");
        verify(chatModel, times(1)).call(any(Prompt.class));
    }

    @Test
    void budgetAdvisorTripsOnMaxStepsBeforeNextCall() {
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(jsonResponse(
                "{\"intent\":\"REFUND\",\"amount_cents\":5000,\"reason\":\"尺码不合适\",\"policy_query\":\"退货\"}",
                10, 5));

        OpenAiAgentLlmClient client = new OpenAiAgentLlmClient(chatModel, "MiniMax-M3.1-Flash");
        LlmCallContext ctx = new LlmCallContext("th-steps", "tr-steps", 2, 20000);

        client.analyze("第 1 步", "orderId=ORD-A-001", ctx);
        client.analyze("第 2 步", "orderId=ORD-A-001", ctx);

        assertThatThrownBy(() -> client.analyze("第 3 步", "orderId=ORD-A-001", ctx))
                .isInstanceOf(AgentBudgetExceededException.class)
                .hasMessageContaining("step");
        verify(chatModel, times(2)).call(any(Prompt.class));
    }

    @Test
    void traceAndMetricsAdvisorBindsAndClearsMdcAndRecordsLatencyAndTokens() {
        ChatModel chatModel = mock(ChatModel.class);
        AtomicReference<String> observedTraceId = new AtomicReference<>();
        AtomicReference<String> observedThreadId = new AtomicReference<>();
        AtomicInteger attempts = new AtomicInteger();
        when(chatModel.call(any(Prompt.class))).thenAnswer(inv -> {
            observedTraceId.set(MDC.get("traceId"));
            observedThreadId.set(MDC.get("threadId"));
            if (attempts.incrementAndGet() == 2) {
                throw new RuntimeException("simulated failure");
            }
            return jsonResponse(
                    "{\"intent\":\"REFUND\",\"amount_cents\":5000,\"reason\":\"尺码不合适\",\"policy_query\":\"退货\"}",
                    22, 18);
        });

        OpenAiAgentLlmClient client = new OpenAiAgentLlmClient(chatModel, "MiniMax-M3.1-Flash");
        LlmCallContext ctx = new LlmCallContext("th-trace-1", "tr-trace-9", 8, 20000);

        client.analyze("申请退款 50 元", "orderId=ORD-A-001", ctx);

        assertThat(observedTraceId.get()).isEqualTo("tr-trace-9");
        assertThat(observedThreadId.get()).isEqualTo("th-trace-1");
        assertThat(MDC.get("traceId")).isNull();
        assertThat(MDC.get("threadId")).isNull();
        assertThat(ctx.promptTokens()).isEqualTo(22);
        assertThat(ctx.completionTokens()).isEqualTo(18);
        assertThat(ctx.callCount()).isEqualTo(1);
        assertThat(ctx.lastLatencyMs()).isGreaterThanOrEqualTo(0L);

        assertThatThrownBy(() -> client.analyze("触发异常", "orderId=ORD-A-001", ctx))
                .isInstanceOf(RuntimeException.class);
        assertThat(MDC.get("traceId")).isNull();
        assertThat(MDC.get("threadId")).isNull();
    }

    private ChatResponse jsonResponse(String json, int promptTokens, int completionTokens) {
        AssistantMessage message = new AssistantMessage(json);
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(promptTokens, completionTokens))
                .build();
        return new ChatResponse(List.of(new Generation(message)), metadata);
    }
}
