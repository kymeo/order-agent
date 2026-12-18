package com.orderagent.mcp.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orderagent.mcp.callback.RefundCallbackPublisher;
import com.orderagent.mcp.config.OrderMcpProperties;
import com.orderagent.mcp.gateway.db.LedgerRecord;
import com.orderagent.mcp.gateway.db.LedgerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WriteGatewayTest {

    @Mock
    private LedgerRepository ledgerRepository;

    @Mock
    private RefundWriteService refundWriteService;

    @Mock
    private ApprovalWriteService approvalWriteService;

    @Mock
    private OrderOpsWriteService orderOpsWriteService;

    @Mock
    private RefundCallbackPublisher callbackPublisher;

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private RLock lock;

    private ObjectMapper objectMapper;
    private OrderMcpProperties properties;
    private WriteGateway gateway;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        properties = new OrderMcpProperties();
        gateway = new WriteGateway(
                ledgerRepository,
                refundWriteService,
                approvalWriteService,
                orderOpsWriteService,
                callbackPublisher,
                redissonClient,
                objectMapper,
                properties);
        lenient().when(redissonClient.getLock(anyString())).thenReturn(lock);
        lenient().when(lock.isHeldByCurrentThread()).thenReturn(true);
    }

    @Test
    void transientFailureKeepsLedgerInProgressSoRetrySucceedsAndThirdCallReplays() throws Exception {
        Map<String, LedgerRecord> ledger = new ConcurrentHashMap<>();
        when(ledgerRepository.claim(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(inv -> {
                    String opId = inv.getArgument(0);
                    return ledger.putIfAbsent(opId, new LedgerRecord(opId, "IN_PROGRESS", null)) == null;
                });
        when(ledgerRepository.find(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(ledger.get(inv.getArgument(0))));
        lenient().doAnswer(inv -> {
            String opId = inv.getArgument(0);
            String responseJson = inv.getArgument(1);
            ledger.computeIfPresent(opId, (k, v) -> "IN_PROGRESS".equals(v.status())
                    ? new LedgerRecord(opId, "FAILED", responseJson)
                    : v);
            return null;
        }).when(ledgerRepository).markFailed(anyString(), anyString());

        lenient().when(lock.tryLock(anyLong(), any(TimeUnit.class))).thenReturn(true);
        lenient().when(lock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(true);

        AtomicInteger attempts = new AtomicInteger();
        when(refundWriteService.submitRefund(anyString(), any(RefundRequest.class)))
                .thenAnswer(inv -> {
                    String opId = inv.getArgument(0);
                    if (attempts.incrementAndGet() == 1) {
                        throw new RuntimeException("transient DB connection drop");
                    }
                    ToolResponse success = new ToolResponse(
                            true,
                            opId,
                            "AUTO_APPROVE_FAST",
                            "AUTO_FAST_UNDER_50_YUAN",
                            "Approved",
                            Map.of("refund_id", "RF-1", "txn_id", "TX-1", "amount_cents", 5000L),
                            false);
                    ledger.put(opId, new LedgerRecord(opId, "SUCCEEDED", objectMapper.writeValueAsString(success)));
                    return success;
                });

        RefundRequest req = new RefundRequest("TK-A-001", "ORD-A-001", 5000L, "尺码不合适", null);

        ToolResponse first = gateway.submitRefund(req);
        assertThat(first.ok()).isFalse();
        assertThat(first.ruleCode()).isEqualTo("ERR_INTERNAL");
        assertThat(first.replayed()).isFalse();
        verify(ledgerRepository, never()).markFailed(anyString(), anyString());
        assertThat(ledger.get(first.operationId()).status()).isEqualTo("IN_PROGRESS");

        ToolResponse second = gateway.submitRefund(req);
        assertThat(second.ok()).isTrue();
        assertThat(second.replayed()).isFalse();
        assertThat(second.operationId()).isEqualTo(first.operationId());
        assertThat(second.decision()).isEqualTo("AUTO_APPROVE_FAST");

        ToolResponse third = gateway.submitRefund(req);
        assertThat(third.ok()).isTrue();
        assertThat(third.replayed()).isTrue();
        assertThat(third.operationId()).isEqualTo(first.operationId());
        assertThat(third.decision()).isEqualTo("AUTO_APPROVE_FAST");

        verify(refundWriteService, times(2)).submitRefund(eq(first.operationId()), any(RefundRequest.class));
        verify(callbackPublisher, times(1)).publishSuccess(first.operationId(), "RF-1", "TX-1", 5000L);
        verify(lock, times(2)).unlock();
    }

    @Test
    void defaultLockConfigUsesTwoArgTryLockForRedissonWatchdog() throws Exception {
        assertThat(properties.getLock().getLeaseMs()).isEqualTo(-1L);
        when(ledgerRepository.claim(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(true);
        lenient().when(lock.tryLock(properties.getLock().getWaitMs(), TimeUnit.MILLISECONDS))
                .thenReturn(true);
        when(refundWriteService.submitRefund(anyString(), any(RefundRequest.class)))
                .thenAnswer(inv -> new ToolResponse(
                        true,
                        inv.getArgument(0),
                        "AUTO_APPROVE_FAST",
                        "AUTO_FAST_UNDER_50_YUAN",
                        "Approved",
                        Map.of("refund_id", "RF-1", "txn_id", "TX-1", "amount_cents", 5000L),
                        false));

        ToolResponse res = gateway.submitRefund(new RefundRequest("TK-A-001", "ORD-A-001", 5000L, "尺码不合适", null));
        assertThat(res.ok()).isTrue();

        verify(lock).tryLock(properties.getLock().getWaitMs(), TimeUnit.MILLISECONDS);
        verify(lock, never()).tryLock(anyLong(), anyLong(), any(TimeUnit.class));
        verify(lock).unlock();
    }

    @Test
    void explicitPositiveLeaseMsUsesThreeArgTryLock() throws Exception {
        properties.getLock().setLeaseMs(5000L);
        when(ledgerRepository.claim(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(true);
        when(lock.tryLock(properties.getLock().getWaitMs(), 5000L, TimeUnit.MILLISECONDS))
                .thenReturn(true);
        when(refundWriteService.submitRefund(anyString(), any(RefundRequest.class)))
                .thenAnswer(inv -> new ToolResponse(
                        true,
                        inv.getArgument(0),
                        "AUTO_APPROVE_FAST",
                        "AUTO_FAST_UNDER_50_YUAN",
                        "Approved",
                        Map.of("refund_id", "RF-1", "txn_id", "TX-1", "amount_cents", 5000L),
                        false));

        ToolResponse res = gateway.submitRefund(new RefundRequest("TK-A-001", "ORD-A-001", 5000L, "尺码不合适", null));
        assertThat(res.ok()).isTrue();

        verify(lock).tryLock(properties.getLock().getWaitMs(), 5000L, TimeUnit.MILLISECONDS);
        verify(lock, never()).tryLock(anyLong(), any(TimeUnit.class));
        verify(lock).unlock();
    }
}
