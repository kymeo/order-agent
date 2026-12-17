package com.orderagent.mcp.gateway;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orderagent.common.policy.PolicyGuard;
import com.orderagent.common.policy.PolicyGuardResult;
import com.orderagent.mcp.gateway.db.LedgerRecord;
import com.orderagent.mcp.gateway.db.LedgerRepository;
import com.orderagent.mcp.gateway.db.OrderRepository;
import com.orderagent.mcp.gateway.db.OrderRow;
import com.orderagent.mcp.gateway.db.TicketRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Transactional bean for non-refund order operations: address update and after-sales ticket creation.
 */
@Service
public class OrderOpsWriteService {

    private final OrderRepository orderRepository;
    private final LedgerRepository ledgerRepository;
    private final TicketRepository ticketRepository;
    private final ObjectMapper objectMapper;

    public OrderOpsWriteService(OrderRepository orderRepository,
                                LedgerRepository ledgerRepository,
                                TicketRepository ticketRepository,
                                ObjectMapper objectMapper) {
        this.orderRepository = orderRepository;
        this.ledgerRepository = ledgerRepository;
        this.ticketRepository = ticketRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional(rollbackFor = Exception.class)
    public ToolResponse updateShippingAddress(String operationId, AddressUpdateRequest request) {
        Optional<LedgerRecord> existing = ledgerRepository.find(operationId);
        if (existing.isPresent() && !"IN_PROGRESS".equals(existing.get().status())) {
            return readStoredResponse(existing.get()).asReplayed();
        }

        Optional<OrderRow> orderOpt = orderRepository.findByIdForUpdate(request.orderId());
        if (orderOpt.isEmpty()) {
            return reject(operationId, "DENY", "ERR_ORDER_NOT_FOUND",
                    "Order not found: " + request.orderId(), Map.of());
        }
        OrderRow order = orderOpt.get();

        PolicyGuardResult guard = new PolicyGuard().evaluateAddressChange(order.status(), request.newAddress());
        if (!guard.writeAllowed()) {
            return reject(operationId, guard.decision().name(), guard.ruleCode(), guard.reason(), Map.of());
        }
        String address = request.newAddress().trim();
        int updated = orderRepository.updateAddress(order.orderId(), order.version(), address);
        if (updated != 1) {
            throw new IllegalStateException("Order CAS failed for " + order.orderId());
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("order_id", order.orderId());
        data.put("shipping_address", address);
        ToolResponse response = new ToolResponse(
                true, operationId, guard.decision().name(), guard.ruleCode(), guard.reason(), data, false);
        ledgerRepository.finalizeOperation(operationId, "SUCCEEDED", writeJson(response));
        return response;
    }

    @Transactional(rollbackFor = Exception.class)
    public ToolResponse createAfterSalesTicket(String operationId, CreateTicketRequest request) {
        Optional<LedgerRecord> existing = ledgerRepository.find(operationId);
        if (existing.isPresent() && !"IN_PROGRESS".equals(existing.get().status())) {
            return readStoredResponse(existing.get()).asReplayed();
        }

        Optional<OrderRow> orderOpt = orderRepository.findByIdForUpdate(request.orderId());
        if (orderOpt.isEmpty()) {
            return reject(operationId, "DENY", "ERR_ORDER_NOT_FOUND",
                    "Order not found: " + request.orderId(), Map.of());
        }
        OrderRow order = orderOpt.get();
        if (!order.userId().equals(request.userId())) {
            return reject(operationId, "DENY", "ERR_USER_MISMATCH",
                    "User does not own order " + order.orderId(), Map.of());
        }
        if (ticketRepository.existsById(request.ticketId())) {
            return reject(operationId, "DENY", "ERR_TICKET_EXISTS",
                    "After-sales ticket already exists: " + request.ticketId(), Map.of());
        }
        ticketRepository.insert(request.ticketId(), order.orderId(), order.userId(), order.shopId(),
                request.type(), request.summary());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("ticket_id", request.ticketId());
        data.put("order_id", order.orderId());
        data.put("status", "OPEN");
        ToolResponse response = new ToolResponse(
                true, operationId, "ACCEPTED", "TICKET_CREATED", "After-sales ticket created", data, false);
        ledgerRepository.finalizeOperation(operationId, "SUCCEEDED", writeJson(response));
        return response;
    }

    private ToolResponse reject(String operationId, String decision, String ruleCode, String message,
                                Map<String, Object> data) {
        ToolResponse response = new ToolResponse(false, operationId, decision, ruleCode, message, data, false);
        ledgerRepository.finalizeOperation(operationId, "REJECTED", writeJson(response));
        return response;
    }

    private ToolResponse readStoredResponse(LedgerRecord record) {
        try {
            return objectMapper.readValue(record.responseJson(), ToolResponse.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt ledger response for operation " + record.operationId(), e);
        }
    }

    private String writeJson(ToolResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize tool response", e);
        }
    }
}
