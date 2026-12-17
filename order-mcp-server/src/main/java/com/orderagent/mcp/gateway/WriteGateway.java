package com.orderagent.mcp.gateway;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orderagent.common.idempotency.OperationIdGenerator;
import com.orderagent.mcp.callback.RefundCallbackPublisher;
import com.orderagent.mcp.config.OrderMcpProperties;
import com.orderagent.mcp.gateway.db.LedgerRecord;
import com.orderagent.mcp.gateway.db.LedgerRepository;
import org.redisson.api.RLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Write gateway orchestration: server-computed operation_id -> ledger dedupe -> Redisson order lock ->
 * independent transactional bean -> unlock after commit.
 */
@Service
public class WriteGateway {

    private static final String ACTION_SUBMIT_REFUND = "submit_refund";
    private static final String ACTION_CREATE_APPROVAL = "create_approval_task";
    private static final String ACTION_CANCEL_RESERVATION = "cancel_refund_reservation";
    private static final String ACTION_UPDATE_ADDRESS = "update_shipping_address";
    private static final String ACTION_CREATE_TICKET = "create_after_sales_ticket";
    private static final String LOCK_PREFIX = "lock:order:";
    private static final Logger log = LoggerFactory.getLogger(WriteGateway.class);

    private final LedgerRepository ledgerRepository;
    private final RefundWriteService refundWriteService;
    private final ApprovalWriteService approvalWriteService;
    private final OrderOpsWriteService orderOpsWriteService;
    private final RefundCallbackPublisher callbackPublisher;
    private final RedissonClient redissonClient;
    private final ObjectMapper objectMapper;
    private final OrderMcpProperties properties;

    public WriteGateway(LedgerRepository ledgerRepository,
                        RefundWriteService refundWriteService,
                        ApprovalWriteService approvalWriteService,
                        OrderOpsWriteService orderOpsWriteService,
                        RefundCallbackPublisher callbackPublisher,
                        RedissonClient redissonClient,
                        ObjectMapper objectMapper,
                        OrderMcpProperties properties) {
        this.ledgerRepository = ledgerRepository;
        this.refundWriteService = refundWriteService;
        this.approvalWriteService = approvalWriteService;
        this.orderOpsWriteService = orderOpsWriteService;
        this.callbackPublisher = callbackPublisher;
        this.redissonClient = redissonClient;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public ToolResponse submitRefund(RefundRequest request) {
        String ticketId = normalize(request.ticketId());
        String orderId = normalize(request.orderId());
        if (ticketId == null || orderId == null) {
            return invalidArgument("ticket_id and order_id are required");
        }
        String reason = normalizeOrEmpty(request.reason());
        String approvalId = normalize(request.approvalId());

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("amountCents", request.amountCents());
        params.put("reason", reason);
        if (approvalId != null) {
            params.put("approvalId", approvalId);
        }
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("ticket_id", ticketId);
        audit.put("order_id", orderId);
        audit.put("amount_cents", request.amountCents());
        audit.put("reason", reason);
        audit.put("approval_id", approvalId);

        RefundRequest normalized = new RefundRequest(ticketId, orderId, request.amountCents(), reason, approvalId);
        return runWrite(ACTION_SUBMIT_REFUND, ticketId, orderId, params, audit,
                operationId -> refundWriteService.submitRefund(operationId, normalized));
    }

    public ToolResponse createApprovalTask(ApprovalTaskRequest request) {
        String ticketId = normalize(request.ticketId());
        String orderId = normalize(request.orderId());
        String threadId = normalize(request.threadId());
        if (ticketId == null || orderId == null || threadId == null) {
            return invalidArgument("ticket_id, order_id and thread_id are required");
        }
        String ruleCode = normalizeOrEmpty(request.ruleCode());
        String reason = normalizeOrEmpty(request.reason());

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("threadId", threadId);
        params.put("amountCents", request.amountCents());
        params.put("ruleCode", ruleCode);
        params.put("reason", reason);
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("ticket_id", ticketId);
        audit.put("thread_id", threadId);
        audit.put("order_id", orderId);
        audit.put("amount_cents", request.amountCents());
        audit.put("rule_code", ruleCode);
        audit.put("reason", reason);

        ApprovalTaskRequest normalized = new ApprovalTaskRequest(ticketId, threadId, orderId,
                request.amountCents(), ruleCode, reason);
        return runWrite(ACTION_CREATE_APPROVAL, ticketId, orderId, params, audit,
                operationId -> approvalWriteService.createApprovalTask(operationId, normalized));
    }

    public ToolResponse cancelRefundReservation(CancelReservationRequest request) {
        String ticketId = normalize(request.ticketId());
        String orderId = normalize(request.orderId());
        String approvalId = normalize(request.approvalId());
        if (ticketId == null || orderId == null || approvalId == null) {
            return invalidArgument("ticket_id, order_id and approval_id are required");
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("approvalId", approvalId);
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("ticket_id", ticketId);
        audit.put("order_id", orderId);
        audit.put("approval_id", approvalId);

        CancelReservationRequest normalized = new CancelReservationRequest(ticketId, orderId, approvalId);
        return runWrite(ACTION_CANCEL_RESERVATION, ticketId, orderId, params, audit,
                operationId -> approvalWriteService.cancelRefundReservation(operationId, normalized));
    }

    public ToolResponse updateShippingAddress(AddressUpdateRequest request) {
        String ticketId = normalize(request.ticketId());
        String orderId = normalize(request.orderId());
        if (ticketId == null || orderId == null) {
            return invalidArgument("ticket_id and order_id are required");
        }
        String newAddress = normalizeOrEmpty(request.newAddress());
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("newAddress", newAddress);
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("ticket_id", ticketId);
        audit.put("order_id", orderId);
        audit.put("new_address", newAddress);

        AddressUpdateRequest normalized = new AddressUpdateRequest(ticketId, orderId, newAddress);
        return runWrite(ACTION_UPDATE_ADDRESS, ticketId, orderId, params, audit,
                operationId -> orderOpsWriteService.updateShippingAddress(operationId, normalized));
    }

    public ToolResponse createAfterSalesTicket(CreateTicketRequest request) {
        String ticketId = normalize(request.ticketId());
        String orderId = normalize(request.orderId());
        String userId = normalize(request.userId());
        String type = normalize(request.type());
        if (ticketId == null || orderId == null || userId == null || type == null) {
            return invalidArgument("ticket_id, order_id, user_id and type are required");
        }
        String summary = normalizeOrEmpty(request.summary());
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("userId", userId);
        params.put("type", type);
        params.put("summary", summary);
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("ticket_id", ticketId);
        audit.put("order_id", orderId);
        audit.put("user_id", userId);
        audit.put("type", type);
        audit.put("summary", summary);

        CreateTicketRequest normalized = new CreateTicketRequest(ticketId, orderId, userId, type, summary);
        return runWrite(ACTION_CREATE_TICKET, ticketId, orderId, params, audit,
                operationId -> orderOpsWriteService.createAfterSalesTicket(operationId, normalized));
    }

    private ToolResponse runWrite(String action, String ticketId, String orderId,
                                  Map<String, Object> canonicalParams, Map<String, Object> auditRequest,
                                  Function<String, ToolResponse> transactionalCall) {
        String operationId = OperationIdGenerator.generate(ticketId, orderId, action, canonicalParams);
        boolean claimed = ledgerRepository.claim(operationId, ticketId, orderId, action, writeJson(auditRequest));
        if (!claimed) {
            Optional<ToolResponse> stored = storedResponse(operationId);
            if (stored.isPresent()) {
                return stored.get().asReplayed();
            }
        }

        RLock lock = redissonClient.getLock(LOCK_PREFIX + orderId);
        boolean acquired = false;
        ToolResponse response;
        try {
            acquired = lock.tryLock(properties.getLock().getWaitMs(), properties.getLock().getLeaseMs(), TimeUnit.MILLISECONDS);
            if (!acquired) {
                return new ToolResponse(false, operationId, "ERROR", "ERR_ORDER_LOCK_TIMEOUT",
                        "Timed out waiting for order lock: " + orderId, Map.of(), false);
            }
            response = transactionalCall.apply(operationId);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ToolResponse(false, operationId, "ERROR", "ERR_LOCK_INTERRUPTED",
                    "Interrupted while waiting for order lock", Map.of(), false);
        } catch (RuntimeException e) {
            return markFailed(operationId, e);
        } finally {
            if (acquired && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }

        // The transaction is committed and the lock released; now the simulated payment channel emits its callback.
        if (ACTION_SUBMIT_REFUND.equals(action) && response.ok() && !response.replayed()) {
            publishRefundCallback(operationId, response);
        }
        return response;
    }

    private void publishRefundCallback(String operationId, ToolResponse response) {
        try {
            callbackPublisher.publishSuccess(
                    operationId,
                    String.valueOf(response.data().get("refund_id")),
                    String.valueOf(response.data().get("txn_id")),
                    ((Number) response.data().get("amount_cents")).longValue());
        } catch (RuntimeException e) {
            // The refund is already accepted and durable; the callback can be replayed/retried out of band.
            log.warn("Failed to publish refund callback for operation {}: {}", operationId, e.getMessage());
        }
    }

    private ToolResponse invalidArgument(String message) {
        return new ToolResponse(false, null, "DENY", "ERR_INVALID_ARGUMENT", message, Map.of(), false);
    }

    private Optional<ToolResponse> storedResponse(String operationId) {
        Optional<LedgerRecord> record = ledgerRepository.find(operationId);
        if (record.isEmpty() || "IN_PROGRESS".equals(record.get().status())) {
            return Optional.empty();
        }
        try {
            return Optional.of(objectMapper.readValue(record.get().responseJson(), ToolResponse.class));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt ledger response for operation " + operationId, e);
        }
    }

    private ToolResponse markFailed(String operationId, RuntimeException error) {
        ToolResponse response = new ToolResponse(false, operationId, "ERROR", "ERR_INTERNAL",
                "Internal error while processing operation", Map.of(), false);
        try {
            ledgerRepository.markFailed(operationId, objectMapper.writeValueAsString(response));
        } catch (Exception ignored) {
            // best-effort: the original failure is returned to the caller
        }
        return response;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize ledger JSON", e);
        }
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String normalizeOrEmpty(String value) {
        String normalized = normalize(value);
        return normalized == null ? "" : normalized;
    }
}
