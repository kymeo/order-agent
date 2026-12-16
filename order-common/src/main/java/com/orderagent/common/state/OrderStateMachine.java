package com.orderagent.common.state;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic order state machine enforcing precondition checks and terminal-state irreversibility.
 */
public final class OrderStateMachine {

    private static final Set<OrderStatus> TERMINAL_STATES = EnumSet.of(OrderStatus.REFUNDED, OrderStatus.CLOSED);

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED = new EnumMap<>(OrderStatus.class);

    static {
        ALLOWED.put(OrderStatus.PAID, EnumSet.of(OrderStatus.SHIPPED, OrderStatus.REFUND_PENDING, OrderStatus.CLOSED));
        ALLOWED.put(OrderStatus.SHIPPED, EnumSet.of(OrderStatus.DELIVERED, OrderStatus.REFUND_PENDING));
        ALLOWED.put(OrderStatus.DELIVERED, EnumSet.of(OrderStatus.REFUND_PENDING, OrderStatus.CLOSED));
        ALLOWED.put(OrderStatus.PARTIAL_REFUNDED, EnumSet.of(OrderStatus.REFUND_PENDING, OrderStatus.CLOSED));
        ALLOWED.put(OrderStatus.REFUND_PENDING, EnumSet.of(
                OrderStatus.REFUNDED,
                OrderStatus.PARTIAL_REFUNDED,
                OrderStatus.PAID,
                OrderStatus.SHIPPED,
                OrderStatus.DELIVERED
        ));
        ALLOWED.put(OrderStatus.REFUNDED, EnumSet.noneOf(OrderStatus.class));
        ALLOWED.put(OrderStatus.CLOSED, EnumSet.noneOf(OrderStatus.class));
    }

    private OrderStateMachine() {
    }

    public static boolean isTerminal(OrderStatus status) {
        Objects.requireNonNull(status, "status must not be null");
        return TERMINAL_STATES.contains(status);
    }

    public static boolean canTransition(OrderStatus from, OrderStatus to) {
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(to, "to must not be null");
        if (isTerminal(from)) {
            return false;
        }
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    public static void assertTransition(OrderStatus from, OrderStatus to) {
        if (!canTransition(from, to)) {
            throw new IllegalStateTransitionException(from, to);
        }
    }

    public static boolean canRequestRefund(OrderStatus status) {
        return status == OrderStatus.PAID
                || status == OrderStatus.SHIPPED
                || status == OrderStatus.DELIVERED
                || status == OrderStatus.PARTIAL_REFUNDED;
    }
}
