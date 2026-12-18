package com.orderagent.agent.llm;

import com.orderagent.agent.advisor.AgentBudgetExceededException;
import com.orderagent.agent.advisor.LlmCallContext;
import com.orderagent.agent.config.AgentProperties;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentLlmRouterTest {

    @Test
    void autoModeFallsBackPerCallAndRecoversOnNextCall() {
        AgentProperties properties = properties("auto");
        ChatModel chatModel = mock(ChatModel.class);
        AtomicInteger calls = new AtomicInteger();
        when(chatModel.call(any(Prompt.class))).thenAnswer(inv -> {
            if (calls.incrementAndGet() == 1) {
                throw new RuntimeException("transient 503");
            }
            return jsonResponse();
        });
        AgentLlmRouter router = new AgentLlmRouter(properties, providerOf(chatModel));

        AgentLlmClient.Proposal first = router.analyze("申请退款 50 元，尺码不合适", "orderId=ORD-A-001");
        assertThat(first.mode()).isEqualTo("offline-rule");
        assertThat(router.mode()).isEqualTo("offline-rule");

        AgentLlmClient.Proposal second = router.analyze("申请退款 50 元，尺码不合适", "orderId=ORD-A-001");
        assertThat(second.mode()).isEqualTo("real");
        assertThat(second.intent()).isEqualTo("REFUND");
        assertThat(second.amountCents()).isEqualTo(5000L);
        assertThat(router.mode()).isEqualTo("real");
        verify(chatModel, times(2)).call(any(Prompt.class));
    }

    @Test
    void realModeRethrowsOnError() {
        AgentProperties properties = properties("real");
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenThrow(new RuntimeException("upstream timeout"));
        AgentLlmRouter router = new AgentLlmRouter(properties, providerOf(chatModel));

        assertThatThrownBy(() -> router.analyze("申请退款 50 元", "orderId=ORD-A-001"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("upstream timeout");
    }

    @Test
    void offlineRuleModeNeverCallsRealModel() {
        AgentProperties properties = properties("offline-rule");
        ChatModel chatModel = mock(ChatModel.class);
        AgentLlmRouter router = new AgentLlmRouter(properties, providerOf(chatModel));

        AgentLlmClient.Proposal proposal = router.analyze("申请退款 50 元，尺码不合适", "orderId=ORD-A-001");

        assertThat(proposal.mode()).isEqualTo("offline-rule");
        assertThat(router.mode()).isEqualTo("offline-rule");
        verify(chatModel, never()).call(any(Prompt.class));
    }

    @Test
    void packagePrivateConstructorSupportsPerCallFallbackWithoutLatching() {
        AgentLlmClient real = mock(AgentLlmClient.class);
        when(real.mode()).thenReturn("real");
        when(real.model()).thenReturn("MiniMax-M3.1-Flash");
        AgentLlmClient.Proposal realProposal = new AgentLlmClient.Proposal(
                "REFUND", 5000L, "尺码不合适", "退货", new AgentLlmClient.Usage(10, 5), "real");
        when(real.analyze(any(), any()))
                .thenThrow(new RuntimeException("rate limited"))
                .thenReturn(realProposal);

        AgentLlmRouter router = new AgentLlmRouter(properties("auto"), real, new OfflineRuleLlmClient());
        assertThat(router.mode()).isEqualTo("real");
        assertThat(router.model()).isEqualTo("MiniMax-M3.1-Flash");

        AgentLlmClient.Proposal fallback = router.analyze("申请退款 50 元，尺码不合适", "orderId=ORD-A-001");
        assertThat(fallback.mode()).isEqualTo("offline-rule");
        assertThat(router.mode()).isEqualTo("offline-rule");
        assertThat(router.model()).isEqualTo("offline-rule");

        AgentLlmClient.Proposal recovered = router.analyze("申请退款 50 元，尺码不合适", "orderId=ORD-A-001");
        assertThat(recovered.mode()).isEqualTo("real");
        assertThat(router.mode()).isEqualTo("real");
        assertThat(router.model()).isEqualTo("MiniMax-M3.1-Flash");
        verify(real, times(2)).analyze(any(), any());
    }

    @Test
    void packagePrivateOfflineModeNeverInvokesRealClient() {
        AgentLlmClient real = mock(AgentLlmClient.class);
        when(real.mode()).thenReturn("real");
        AgentLlmRouter router = new AgentLlmRouter(properties("offline-rule"), real, new OfflineRuleLlmClient());

        AgentLlmClient.Proposal proposal = router.analyze("申请退款 50 元", "orderId=ORD-A-001");

        assertThat(proposal.mode()).isEqualTo("offline-rule");
        assertThat(router.mode()).isEqualTo("offline-rule");
        verify(real, never()).analyze(any(), any());
    }

    @Test
    void autoModeRethrowsBudgetExceededInsteadOfFallingBack() {
        AgentLlmClient real = mock(AgentLlmClient.class);
        when(real.mode()).thenReturn("real");
        when(real.analyze(any(), any(), any())).thenThrow(
                new AgentBudgetExceededException("TOKENS", 25000, 20000, "token budget exceeded"));
        AgentLlmRouter router = new AgentLlmRouter(properties("auto"), real, new OfflineRuleLlmClient());
        LlmCallContext ctx = new LlmCallContext("th-budget", "tr-budget", 8, 20000);

        assertThatThrownBy(() -> router.analyze("申请退款 50 元", "orderId=ORD-A-001", ctx))
                .isInstanceOf(AgentBudgetExceededException.class);
    }

    @Test
    void reactStepAutoModeFallsBackPerCallAndRecoversWithoutLatching() {
        AgentLlmClient real = mock(AgentLlmClient.class);
        when(real.mode()).thenReturn("real");
        AgentLlmClient.ReactAction realStep = new AgentLlmClient.ReactAction(
                "查订单", "get_order", java.util.Map.of("order_id", "ORD-A-001"),
                null, new AgentLlmClient.Usage(11, 7), "real");
        when(real.reactStep(any(), any(), any()))
                .thenThrow(new RuntimeException("transient 502"))
                .thenReturn(realStep)
                .thenThrow(new AgentBudgetExceededException("STEPS", 9, 8, "step budget exceeded"));

        AgentLlmRouter router = new AgentLlmRouter(properties("auto"), real, new OfflineRuleLlmClient());
        LlmCallContext ctx = new LlmCallContext("th-react-router", "tr-react-router", 8, 20000);

        AgentLlmClient.ReactAction first = router.reactStep("申请退款 50 元", "ORDER_ID: ORD-A-001\n", ctx);
        assertThat(first.mode()).isEqualTo("offline-rule");
        assertThat(first.action()).isEqualTo("get_order");
        assertThat(router.mode()).isEqualTo("offline-rule");

        AgentLlmClient.ReactAction second = router.reactStep("申请退款 50 元", "ORDER_ID: ORD-A-001\n", ctx);
        assertThat(second.mode()).isEqualTo("real");
        assertThat(router.mode()).isEqualTo("real");

        assertThatThrownBy(() -> router.reactStep("申请退款 50 元", "ORDER_ID: ORD-A-001\n", ctx))
                .isInstanceOf(AgentBudgetExceededException.class);
    }

    private AgentProperties properties(String mode) {
        AgentProperties properties = new AgentProperties();
        properties.getLlm().setMode(mode);
        properties.getLlm().setModel("MiniMax-M3.1-Flash");
        return properties;
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<ChatModel> providerOf(ChatModel chatModel) {
        ObjectProvider<ChatModel> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(chatModel);
        return provider;
    }

    private ChatResponse jsonResponse() {
        AssistantMessage message = new AssistantMessage(
                "{\"intent\":\"REFUND\",\"amount_cents\":5000,\"reason\":\"尺码不合适\",\"policy_query\":\"退货\"}");
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(12, 8))
                .build();
        return new ChatResponse(List.of(new Generation(message)), metadata);
    }
}
