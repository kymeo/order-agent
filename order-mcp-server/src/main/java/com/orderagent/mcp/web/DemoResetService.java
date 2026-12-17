package com.orderagent.mcp.web;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;

@Service
public class DemoResetService {

    private static final String SEED_SCRIPT = "db/migration/biz/V2__biz_seed.sql";

    private final JdbcTemplate jdbc;

    public DemoResetService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Truncates every business table and re-applies the exact V2 seed script used by Flyway in one transaction.
     */
    @Transactional(rollbackFor = Exception.class)
    public void reset() {
        jdbc.execute("TRUNCATE TABLE refund_callback_dlq, approval_tasks, after_sales_tickets, buyer_wallets, "
                + "payment_transactions, tool_execution_ledger, refund_records, orders, shop_policy_rules "
                + "RESTART IDENTITY CASCADE");
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            ScriptUtils.executeSqlScript(connection, new EncodedResource(
                    new ClassPathResource(SEED_SCRIPT), StandardCharsets.UTF_8));
            return null;
        });
    }
}
