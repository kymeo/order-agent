package com.orderagent.mcp.tools;

import com.orderagent.mcp.gateway.AddressUpdateRequest;
import com.orderagent.mcp.gateway.ApprovalTaskRequest;
import com.orderagent.mcp.gateway.CancelReservationRequest;
import com.orderagent.mcp.gateway.CreateTicketRequest;
import com.orderagent.mcp.gateway.RefundRequest;
import com.orderagent.mcp.gateway.ToolResponse;
import com.orderagent.mcp.gateway.WriteGateway;
import com.orderagent.mcp.read.OrderQueryService;
import com.orderagent.mcp.read.ReadResult;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * MCP tool surface exposed over Streamable HTTP at /mcp. Read tools are pure queries; write tools all go
 * through the transactional WriteGateway (operation_id ledger + Redisson lock + PolicyGuard).
 */
@Component
public class OrderMcpTools {

    private final OrderQueryService queryService;
    private final WriteGateway writeGateway;

    public OrderMcpTools(OrderQueryService queryService, WriteGateway writeGateway) {
        this.queryService = queryService;
        this.writeGateway = writeGateway;
    }

    @Tool(name = "get_order", description = "Read one order by order_id: status, integer-cent amounts, dates, category, VIP/high-risk/opened flags and address.")
    public ReadResult get_order(
            @ToolParam(description = "Order id, e.g. ORD-A-001") String order_id) {
        return queryService.getOrder(order_id);
    }

    @Tool(name = "list_user_orders", description = "List every order belonging to a buyer user_id, newest first.")
    public ReadResult list_user_orders(
            @ToolParam(description = "Buyer user id, e.g. USR-2001") String user_id) {
        return queryService.listUserOrders(user_id);
    }

    @Tool(name = "get_logistics", description = "Read shipping address, tracking number, logistics status and delivered date for an order.")
    public ReadResult get_logistics(
            @ToolParam(description = "Order id, e.g. ORD-A-001") String order_id) {
        return queryService.getLogistics(order_id);
    }

    @Tool(name = "get_refund_status", description = "Read order status, paid/refunded amounts and all refund records plus approval tasks for an order.")
    public ReadResult get_refund_status(
            @ToolParam(description = "Order id, e.g. ORD-A-001") String order_id) {
        return queryService.getRefundStatus(order_id);
    }

    @Tool(name = "evaluate_refund_policy", description = "Deterministically evaluate a refund with the Java PolicyGuard and the shop policy version effective on the order date. Zero writes: returns decision, rule_code, approved_amount_cents, write_allowed, policy_version.")
    public ReadResult evaluate_refund_policy(
            @ToolParam(description = "After-sales ticket id") String ticket_id,
            @ToolParam(description = "Order id") String order_id,
            @ToolParam(description = "Requested refund amount in integer cents") long amount_cents,
            @ToolParam(description = "Refund reason text") String reason,
            @ToolParam(description = "Optional evaluation date yyyy-MM-dd; defaults to the configured business date", required = false) String evaluation_date) {
        LocalDate evalDate = null;
        if (evaluation_date != null && !evaluation_date.isBlank()) {
            try {
                evalDate = LocalDate.parse(evaluation_date.trim());
            } catch (DateTimeParseException e) {
                return ReadResult.error("ERR_INVALID_DATE", "evaluation_date must be yyyy-MM-dd");
            }
        }
        return queryService.evaluateRefundPolicy(ticket_id, order_id, amount_cents, reason, evalDate);
    }

    @Tool(name = "submit_refund", description = "Submit a refund through the guarded write gateway. Server computes operation_id, dedupes in the ledger, locks the order and re-runs PolicyGuard. Pass approval_id only for a supervisor-approved HITL reservation with matching order and amount.")
    public ToolResponse submit_refund(
            @ToolParam(description = "After-sales ticket id") String ticket_id,
            @ToolParam(description = "Order id") String order_id,
            @ToolParam(description = "Refund amount in integer cents") long amount_cents,
            @ToolParam(description = "Refund reason text") String reason,
            @ToolParam(description = "Optional supervisor approval_id for approved HITL refunds", required = false) String approval_id) {
        return writeGateway.submitRefund(new RefundRequest(ticket_id, order_id, amount_cents, reason, approval_id));
    }

    @Tool(name = "create_approval_task", description = "Atomically create a PENDING supervisor approval task and reserve the order (order -> REFUND_PENDING, refund -> PENDING_APPROVAL). Only allowed when PolicyGuard returns REQUIRE_HITL.")
    public ToolResponse create_approval_task(
            @ToolParam(description = "After-sales ticket id") String ticket_id,
            @ToolParam(description = "Agent thread id that owns the suspended run") String thread_id,
            @ToolParam(description = "Order id") String order_id,
            @ToolParam(description = "Requested refund amount in integer cents") long amount_cents,
            @ToolParam(description = "PolicyGuard rule code that triggered HITL") String rule_code,
            @ToolParam(description = "Reason text") String reason) {
        return writeGateway.createApprovalTask(new ApprovalTaskRequest(
                ticket_id, thread_id, order_id, amount_cents, rule_code, reason));
    }

    @Tool(name = "cancel_refund_reservation", description = "Roll back an approval reservation: order returns to its previous status, refund and approval become CANCELLED.")
    public ToolResponse cancel_refund_reservation(
            @ToolParam(description = "After-sales ticket id") String ticket_id,
            @ToolParam(description = "Order id") String order_id,
            @ToolParam(description = "Approval task id") String approval_id) {
        return writeGateway.cancelRefundReservation(new CancelReservationRequest(ticket_id, order_id, approval_id));
    }

    @Tool(name = "update_shipping_address", description = "Update the shipping address of a PAID (not yet shipped) order.")
    public ToolResponse update_shipping_address(
            @ToolParam(description = "After-sales ticket id") String ticket_id,
            @ToolParam(description = "Order id") String order_id,
            @ToolParam(description = "New shipping address, at least 6 characters") String new_address) {
        return writeGateway.updateShippingAddress(new AddressUpdateRequest(ticket_id, order_id, new_address));
    }

    @Tool(name = "create_after_sales_ticket", description = "Create an OPEN after-sales ticket for an order owned by the given user_id.")
    public ToolResponse create_after_sales_ticket(
            @ToolParam(description = "New after-sales ticket id") String ticket_id,
            @ToolParam(description = "Order id") String order_id,
            @ToolParam(description = "Buyer user id that must own the order") String user_id,
            @ToolParam(description = "Ticket type, e.g. REFUND") String type,
            @ToolParam(description = "Short summary text") String summary) {
        return writeGateway.createAfterSalesTicket(new CreateTicketRequest(ticket_id, order_id, user_id, type, summary));
    }
}
