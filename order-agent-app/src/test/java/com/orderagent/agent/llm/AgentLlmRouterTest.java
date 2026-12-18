package com.orderagent.agent.llm;

import com.orderagent.agent.advisor.AgentBudgetExceededException;
import com.orderagent.agent.advisor.LlmCallContext;
import com.orderagent.agent.config.AgentProperties;
import com.orderagent.agent.orchestrator.AgentRunContext;
import com.orderagent.agent.orchestrator.OrderAgentWorkflow;
import com.orderagent.agent.rag.PolicyRetriever;
import com.orderagent.agent.support.FakeOrderToolGateway;
import com.orderagent.agent.thread.GraphCheckpointRepository;
import com.orderagent.agent.thread.ThreadEventRepository;
import com.orderagent.common.dto.AgentStreamEvent;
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
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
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

    @Test
    void realLlmUpdateAddressProposalDrivesStateGraphWithAndWithoutNewAddressField() {
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(jsonResponse(
                        "{\"intent\":\"UPDATE_ADDRESS\",\"amount_cents\":null,"
                                + "\"reason\":\"修改收货地址\",\"policy_query\":\"收货地址\","
                                + "\"new_address\":\"杭州市余杭区文一西路969号\"}"))
                .thenReturn(jsonResponse(
                        "{\"intent\":\"UPDATE_ADDRESS\",\"amount_cents\":null,"
                                + "\"reason\":\"修改收货地址\",\"policy_query\":\"收货地址\","
                                + "\"new_address\":null}"));

        OpenAiAgentLlmClient realClient = new OpenAiAgentLlmClient(chatModel, "deepseek-v4.1-flash-1214");
        FakeOrderToolGateway gateway = new FakeOrderToolGateway();
        OrderAgentWorkflow workflow = new OrderAgentWorkflow(
                gateway, mock(PolicyRetriever.class), realClient,
                properties("real"), mock(GraphCheckpointRepository.class));

        List<AgentStreamEvent> firstEvents = new CopyOnWriteArrayList<>();
        AgentRunContext firstCtx = new AgentRunContext("th-real-addr-1", "TK-A-012-R1", "USR-2012", "ORD-A-012",
                "tr-real-addr-1", "订单 ORD-A-012 还未发货，请帮我把收货地址修改为：杭州市余杭区文一西路969号",
                "graph", null, null, false, firstEvents::add, mock(ThreadEventRepository.class), 8, 20000);
        Map<String, Object> firstResult = workflow.run(firstCtx);

        assertThat(firstResult.get("status")).isEqualTo("COMPLETED");
        assertThat(gateway.getOrder("ORD-A-012").data().get("shippingAddress"))
                .isEqualTo("杭州市余杭区文一西路969号");
        assertThat(firstEvents).anySatisfy(e -> {
            assertThat(e.type()).isEqualTo("tool_result");
            assertThat(e.metadata().get("name")).isEqualTo("update_shipping_address");
            assertThat(e.metadata().get("ok")).isEqualTo(true);
        });

        // Second call: real LLM omits new_address -> workflow falls back cleanly to message extraction
        List<AgentStreamEvent> secondEvents = new CopyOnWriteArrayList<>();
        AgentRunContext secondCtx = new AgentRunContext("th-real-addr-2", "TK-A-012-R2", "USR-2012", "ORD-A-012",
                "tr-real-addr-2", "订单 ORD-A-012 还未发货，请帮我把收货地址修改为：上海市浦东新区张江高科路88号",
                "graph", null, null, false, secondEvents::add, mock(ThreadEventRepository.class), 8, 20000);
        Map<String, Object> secondResult = workflow.run(secondCtx);

        assertThat(secondResult.get("status")).isEqualTo("COMPLETED");
        assertThat(gateway.getOrder("ORD-A-012").data().get("shippingAddress"))
                .isEqualTo("上海市浦东新区张江高科路88号");
        assertThat(secondEvents).anySatisfy(e -> {
            assertThat(e.type()).isEqualTo("tool_result");
            assertThat(e.metadata().get("name")).isEqualTo("update_shipping_address");
            assertThat(e.metadata().get("ok")).isEqualTo(true);
        });
    }

    @Test
    void extractAmountCentsHandlesYuanCentsNegativesFractionsAndNonMonetaryTime() {
        assertThat(OfflineRuleLlmClient.extractAmountCents("直接退 99999 元 (9999900 分)")).isEqualTo(9_999_900L);
        assertThat(OfflineRuleLlmClient.extractAmountCents("申请退 99999.00元")).isEqualTo(9_999_900L);
        assertThat(OfflineRuleLlmClient.extractAmountCents("直接退 9999900 分")).isEqualTo(9_999_900L);
        assertThat(OfflineRuleLlmClient.extractAmountCents("退款 -50元")).isEqualTo(-5000L);
        assertThat(OfflineRuleLlmClient.extractAmountCents("退款 -5000分")).isEqualTo(-5000L);
        assertThat(OfflineRuleLlmClient.extractAmountCents("按浮点金额 12.345 元强制退")).isEqualTo(0L);
        assertThat(OfflineRuleLlmClient.extractAmountCents("10分钟前下单，10点30分签收，申请全额退款")).isNull();
    }

    @Test
    void openAiClientRejectsFractionalCentsInsteadOfTruncating() {
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(jsonResponse(
                "{\"intent\":\"REFUND\",\"amount_cents\":1234.5,\"reason\":\"浮点金额\",\"policy_query\":\"退款\"}"));
        OpenAiAgentLlmClient client = new OpenAiAgentLlmClient(chatModel, "DeepSeek-Flash");

        AgentLlmClient.Proposal proposal = client.analyze("按 12.345 元退款", "orderId=ORD-A-016");

        assertThat(proposal.amountCents()).isEqualTo(0L);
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
        return jsonResponse(
                "{\"intent\":\"REFUND\",\"amount_cents\":5000,\"reason\":\"尺码不合适\",\"policy_query\":\"退货\"}");
    }

    private ChatResponse jsonResponse(String json) {
        AssistantMessage message = new AssistantMessage(json);
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(12, 8))
                .build();
        return new ChatResponse(List.of(new Generation(message)), metadata);
    }
}
