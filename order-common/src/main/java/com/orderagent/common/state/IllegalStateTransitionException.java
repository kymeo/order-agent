package com.orderagent.common.state;

public class IllegalStateTransitionException extends RuntimeException {
    private final OrderStatus from;
    private final OrderStatus to;

    public IllegalStateTransitionException(OrderStatus from, OrderStatus to) {
        super("Illegal order state transition: " + from + " -> " + to);
        this.from = from;
        this.to = to;
    }

    public OrderStatus getFrom() {
        return from;
    }

    public OrderStatus getTo() {
        return to;
    }
}
