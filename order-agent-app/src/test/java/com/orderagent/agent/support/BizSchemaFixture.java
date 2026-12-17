package com.orderagent.agent.support;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Shared business schema owned by order-mcp-server; agent-only tests create the contract-compatible
 * approval_tasks table so approval endpoints can be exercised without booting the MCP server.
 */
public final class BizSchemaFixture {

    private BizSchemaFixture() {
    }

    public static void ensureApprovalTasks(JdbcTemplate jdbc) {
        jdbc.execute("CREATE TABLE IF NOT EXISTS approval_tasks ("
                + "approval_id VARCHAR(40) PRIMARY KEY, "
                + "thread_id VARCHAR(64) NOT NULL, "
                + "ticket_id VARCHAR(40) NOT NULL, "
                + "order_id VARCHAR(32) NOT NULL, "
                + "shop_id VARCHAR(16) NOT NULL, "
                + "requested_amount_cents BIGINT NOT NULL CHECK (requested_amount_cents > 0), "
                + "approved_amount_cents BIGINT CHECK (approved_amount_cents IS NULL "
                + "OR (approved_amount_cents > 0 AND approved_amount_cents <= requested_amount_cents)), "
                + "rule_code VARCHAR(64) NOT NULL, "
                + "reason TEXT, "
                + "status VARCHAR(24) NOT NULL CHECK (status IN "
                + "('PENDING','APPROVED','MODIFIED_AND_APPROVED','REJECTED','CANCELLED')), "
                + "supervisor_id VARCHAR(32), "
                + "supervisor_comment TEXT, "
                + "created_at TIMESTAMPTZ NOT NULL DEFAULT now(), "
                + "decided_at TIMESTAMPTZ)");
    }

    /**
     * The fixture table is not owned by Flyway; dropping it after each test keeps repeated full-suite
     * runs idempotent when the shared test database is later re-migrated by order-mcp-server tests.
     */
    public static void dropApprovalTasks(JdbcTemplate jdbc) {
        jdbc.execute("DROP TABLE IF EXISTS approval_tasks");
    }
}
