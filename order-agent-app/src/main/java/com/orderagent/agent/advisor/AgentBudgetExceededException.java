package com.orderagent.agent.advisor;

/**
 * Circuit-breaker exception thrown when a thread exceeds its configured LLM step or token budget.
 */
public class AgentBudgetExceededException extends RuntimeException {

    private final String budgetType;
    private final long current;
    private final long limit;

    public AgentBudgetExceededException(String budgetType, long current, long limit, String message) {
        super(message);
        this.budgetType = budgetType;
        this.current = current;
        this.limit = limit;
    }

    public String budgetType() {
        return budgetType;
    }

    public long current() {
        return current;
    }

    public long limit() {
        return limit;
    }
}
